package io.gommage.sandbox;

/**
 * Such as 10.250.0.16/28. The address is kept as an unsigned 32-bit number in a long, so the sums
 * near 255.255.255.255 do not overflow.
 */
record Ipv4Subnet(long base, int prefix) {

    Ipv4Subnet {
        if (prefix < 0 || prefix > 32) {
            throw new IllegalArgumentException("a prefix is between 0 and 32, but was " + prefix);
        }
        if ((base & (size(prefix) - 1)) != 0) {
            throw new IllegalArgumentException(format(base) + "/" + prefix + " has bits set past its prefix");
        }
    }

    /**
     * @return null if the text is not an IPv4 subnet, such as an IPv6 one
     * @throws IllegalArgumentException if it is one, but with bits set past its prefix
     */
    static Ipv4Subnet parseOrNull(String text) {
        if (text == null) {
            return null;
        }
        int slash = text.indexOf('/');
        if (slash < 0) {
            return null;
        }
        Long base = parseAddress(text.substring(0, slash));
        String prefix = text.substring(slash + 1);
        if (base == null || !prefix.matches("[0-9]{1,2}") || Integer.parseInt(prefix) > 32) {
            return null;
        }
        return new Ipv4Subnet(base, Integer.parseInt(prefix));
    }

    /** @return null if it is not four numbers from 0 to 255 */
    static Long parseAddress(String text) {
        String[] parts = text.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        long address = 0;
        for (String part : parts) {
            if (!part.matches("[0-9]{1,3}") || Integer.parseInt(part) > 255) {
                return null;
            }
            address = address * 256 + Integer.parseInt(part);
        }
        return address;
    }

    long size() {
        return size(prefix);
    }

    /** The index-th subnet of the given prefix inside this one, such as the third /28. */
    Ipv4Subnet part(long index, int partPrefix) {
        return new Ipv4Subnet(base + index * size(partPrefix), partPrefix);
    }

    long parts(int partPrefix) {
        return size() / size(partPrefix);
    }

    boolean overlaps(Ipv4Subnet other) {
        return base < other.base + other.size() && other.base < base + size();
    }

    /** Such as 10.250.0.18 for offset 2 of 10.250.0.16/28. */
    String address(int offset) {
        return format(base + offset);
    }

    @Override
    public String toString() {
        return format(base) + "/" + prefix;
    }

    private static long size(int prefix) {
        return 1L << (32 - prefix);
    }

    private static String format(long address) {
        return (address >> 24 & 255) + "." + (address >> 16 & 255) + "." + (address >> 8 & 255) + "." + (address & 255);
    }
}
