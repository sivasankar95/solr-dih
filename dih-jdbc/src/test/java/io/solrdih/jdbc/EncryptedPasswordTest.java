package io.solrdih.jdbc;

import static org.junit.jupiter.api.Assertions.*;

import io.solrdih.DihException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EncryptedPasswordTest {
  // printf 'demo-secret' | openssl enc -aes-128-cbc -a -salt -md md5 -pass pass:test-key
  static final String ENCRYPTED = "U2FsdGVkX19858BZBkJ+cbpTQ23A/UHbayDnSFXtnWs=";

  @Test
  void readsWhatOpenSslWrote(@TempDir Path dir) throws Exception {
    Path key = Files.writeString(dir.resolve("key"), "test-key");
    assertEquals("demo-secret", EncryptedPassword.decrypt(ENCRYPTED, key));
    Files.writeString(key, "other-key");
    assertThrows(DihException.class, () -> EncryptedPassword.decrypt(ENCRYPTED, key));
  }
}
