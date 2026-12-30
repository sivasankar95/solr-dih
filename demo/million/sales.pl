#!/usr/bin/perl
# Writes the CSV file of the large demo, SALES sales of the editions and branches of seed.sh.
# The lines are the same on every run. A finished file is kept.
use strict;
use warnings;
use POSIX qw(strftime);
$| = 1;

my ($file, $lines, $books) = ("/csv/sales.csv", $ENV{SALES}, $ENV{BOOKS});
my $made = "$file.lines-$lines-$books";
if (-e $made) { print "Already written: $lines sales\n"; exit }
unlink glob "$file*";
$books = 25000 if $books > 25000; # the books that have editions
open my $out, ">", "$file.new" or die "$file.new: $!";
print $out "sale_id,edition,branch,sold_at,quantity,amount,note\n";
for my $n (1 .. $lines) {
  print $out "damaged line\n" if $n % 1_000_000 == 7; # an extra line, which the import leaves out
  my $book = $n * 7919 % $books + 1;
  my $quantity = $n % 4 + 1;
  my $edition = $n % 10_000 == 3 ? "E0-P" : "E$book-" . ($n % 3 ? "P" : "H"); # E0-P does not exist
  printf $out "%d,%s,B%d,%s,%d,%.2f,%s\n", $n, $edition, $n * 31 % 500 + 1,
    strftime("%Y-%m-%dT%H:%M:%SZ", gmtime(1735689600 + $n * 37 % 31_536_000)),
    $quantity, $quantity * (5.99 + $book % 20), $n % 20 ? "" : '"Gift, wrapped"';
  print "$n of $lines sales\n" if $n % 1_000_000 == 0;
}
close $out or die $!;
rename "$file.new", $file or die $!;
open $out, ">", $made or die $!;
print "Wrote $lines sales, ", int((-s $file) / 1e6), " MB\n";
