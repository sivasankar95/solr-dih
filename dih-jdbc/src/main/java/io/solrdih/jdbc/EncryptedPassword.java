package io.solrdih.jdbc;

import io.solrdih.DihException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Reads passwords made for Solr 8's {@code encryptKeyFile} with {@code openssl enc -aes-128-cbc -a
 * -salt -md md5}. The key derivation is weak by today's standards and is kept only for old files.
 */
final class EncryptedPassword {
  private EncryptedPassword() {}

  static String decrypt(String text, Path keyFile) {
    try {
      String keyText = Files.readString(keyFile);
      // Solr 8 used at most the first 100 characters.
      byte[] key = keyText.substring(0, Math.min(100, keyText.length())).getBytes(StandardCharsets.UTF_8);
      byte[] data = Base64.getMimeDecoder().decode(text);
      if (data.length < 32
          || !new String(data, 0, 8, StandardCharsets.US_ASCII).equals("Salted__")) {
        throw new DihException("The encrypted password is not in OpenSSL's salted format");
      }
      byte[] salt = Arrays.copyOfRange(data, 8, 16);
      // Solr 8 tried the key sizes in this order too.
      for (int bits : new int[] {256, 192, 128}) {
        byte[] derived = derive(key, salt, bits / 8 + 16);
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(
            Cipher.DECRYPT_MODE,
            new SecretKeySpec(derived, 0, bits / 8, "AES"),
            new IvParameterSpec(derived, bits / 8, 16));
        try {
          String plain =
              new String(c.doFinal(data, 16, data.length - 16), StandardCharsets.UTF_8).trim();
          if (plain.chars().noneMatch(ch -> ch < 32 || ch == 0xFFFD)) {
            return plain;
          }
        } catch (GeneralSecurityException wrongSize) {
          // Try the next key size.
        }
      }
      throw new DihException("The key in encryptKeyFile does not decrypt the password");
    } catch (IOException e) {
      throw new DihException("Cannot read encryptKeyFile", e);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      throw new DihException("Cannot decrypt the password", e);
    }
  }

  private static byte[] derive(byte[] key, byte[] salt, int length) throws GeneralSecurityException {
    MessageDigest md5 = MessageDigest.getInstance("MD5");
    byte[] out = new byte[0];
    byte[] last = new byte[0];
    while (out.length < length) {
      md5.update(last);
      md5.update(key);
      last = md5.digest(salt);
      int at = out.length;
      out = Arrays.copyOf(out, at + last.length);
      System.arraycopy(last, 0, out, at, last.length);
    }
    return out;
  }
}
