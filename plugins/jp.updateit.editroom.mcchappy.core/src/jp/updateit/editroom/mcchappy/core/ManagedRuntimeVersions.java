package jp.updateit.editroom.mcchappy.core;

import java.math.BigInteger;

/** Ordering of concrete version directory names accepted by the managed installers. */
final class ManagedRuntimeVersions {
    private ManagedRuntimeVersions() {
    }

    static int compare(String left, String right) {
        String[] a = left.split("-", 2);
        String[] b = right.split("-", 2);
        int release = compareParts(a[0], b[0]);
        if (release != 0) {
            return release;
        }
        if (a.length != b.length) {
            return a.length == 1 ? 1 : -1;  // A final release follows all of its previews.
        }
        return a.length == 1 ? 0 : compareParts(a[1], b[1]);
    }

    private static int compareParts(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        for (int index = 0; index < Math.min(a.length, b.length); index++) {
            String x = a[index];
            String y = b[index];
            if (x.equals(y)) {
                continue;
            }
            boolean xn = !x.isEmpty() && x.chars().allMatch(Character::isDigit);
            boolean yn = !y.isEmpty() && y.chars().allMatch(Character::isDigit);
            if (xn != yn) {
                return xn ? -1 : 1;
            }
            int comparison = xn ? new BigInteger(x).compareTo(new BigInteger(y)) : x.compareTo(y);
            if (comparison != 0) {
                return comparison;
            }
        }
        return Integer.compare(a.length, b.length);
    }
}
