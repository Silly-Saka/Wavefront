package wavefront.acoustics;

import java.util.Arrays;

/**
 * Small look-up tables keyed by a block position packed into a long, for the searches that ask
 * about tens of thousands of cells for one sound. Java's own HashMap keeps every key and value as
 * a separate object, which made the look-ups a large part of a search; these keep them in
 * plain arrays (open addressing, linear probing). Measured on a test world, the same route search
 * went from 10.2 ms to 6.3 ms and the search through solid blocks from 7.5 ms to 4.9 ms, with the
 * same answers.
 *
 * Not safe for use from several threads at once: each search makes its own.
 */
public final class LongMaps {
    private LongMaps() {}

    /** No real position packs to this (it would lie outside the world). */
    private static final long EMPTY = Long.MIN_VALUE;

    private static int slot(long key, int mask) {
        long h = key * 0x9E3779B97F4A7C15L;
        return (int) (h >>> 32 ^ h) & mask;
    }

    private static int sizeFor(int expected) {
        int n = 16;
        while (n < expected * 2) n <<= 1;
        return n;
    }

    /** Positions to a number. */
    public static final class ToDouble {
        private long[] keys;
        private double[] values;
        private int size, mask;

        public ToDouble(int expected) {
            int n = sizeFor(expected);
            keys = new long[n];
            values = new double[n];
            Arrays.fill(keys, EMPTY);
            mask = n - 1;
        }

        public double get(long key, double otherwise) {
            for (int i = slot(key, mask); ; i = (i + 1) & mask) {
                long k = keys[i];
                if (k == key) return values[i];
                if (k == EMPTY) return otherwise;
            }
        }

        public void put(long key, double value) {
            for (int i = slot(key, mask); ; i = (i + 1) & mask) {
                long k = keys[i];
                if (k == key) {
                    values[i] = value;
                    return;
                }
                if (k == EMPTY) {
                    keys[i] = key;
                    values[i] = value;
                    if (++size * 2 > keys.length) grow();
                    return;
                }
            }
        }

        private void grow() {
            long[] oldKeys = keys;
            double[] oldValues = values;
            int n = oldKeys.length * 2;
            keys = new long[n];
            values = new double[n];
            Arrays.fill(keys, EMPTY);
            mask = n - 1;
            size = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldKeys[i] != EMPTY) put(oldKeys[i], oldValues[i]);
            }
        }
    }

    /** Positions to a small number (0 to 126); {@link #get} gives -1 for a position not put in. */
    public static final class ToByte {
        private long[] keys;
        private byte[] values;
        private int size, mask;

        public ToByte(int expected) {
            int n = sizeFor(expected);
            keys = new long[n];
            values = new byte[n];
            Arrays.fill(keys, EMPTY);
            mask = n - 1;
        }

        public int get(long key) {
            for (int i = slot(key, mask); ; i = (i + 1) & mask) {
                long k = keys[i];
                if (k == key) return values[i];
                if (k == EMPTY) return -1;
            }
        }

        public void put(long key, byte value) {
            for (int i = slot(key, mask); ; i = (i + 1) & mask) {
                long k = keys[i];
                if (k == key) {
                    values[i] = value;
                    return;
                }
                if (k == EMPTY) {
                    keys[i] = key;
                    values[i] = value;
                    if (++size * 2 > keys.length) grow();
                    return;
                }
            }
        }

        private void grow() {
            long[] oldKeys = keys;
            byte[] oldValues = values;
            int n = oldKeys.length * 2;
            keys = new long[n];
            values = new byte[n];
            Arrays.fill(keys, EMPTY);
            mask = n - 1;
            size = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldKeys[i] != EMPTY) put(oldKeys[i], oldValues[i]);
            }
        }
    }

    /** Positions to anything; {@link #get} gives null for a position not put in. */
    public static final class ToObject<V> {
        private long[] keys;
        private Object[] values;
        private int size, mask;

        public ToObject(int expected) {
            int n = sizeFor(expected);
            keys = new long[n];
            values = new Object[n];
            Arrays.fill(keys, EMPTY);
            mask = n - 1;
        }

        public boolean isEmpty() {
            return size == 0;
        }

        @SuppressWarnings("unchecked")
        public V get(long key) {
            for (int i = slot(key, mask); ; i = (i + 1) & mask) {
                long k = keys[i];
                if (k == key) return (V) values[i];
                if (k == EMPTY) return null;
            }
        }

        public void put(long key, V value) {
            for (int i = slot(key, mask); ; i = (i + 1) & mask) {
                long k = keys[i];
                if (k == key) {
                    values[i] = value;
                    return;
                }
                if (k == EMPTY) {
                    keys[i] = key;
                    values[i] = value;
                    if (++size * 2 > keys.length) grow();
                    return;
                }
            }
        }

        /** Everything put in, in no particular order. */
        @SuppressWarnings("unchecked")
        public java.util.List<V> values() {
            java.util.List<V> out = new java.util.ArrayList<>(size);
            for (int i = 0; i < keys.length; i++) {
                if (keys[i] != EMPTY) out.add((V) values[i]);
            }
            return out;
        }

        @SuppressWarnings("unchecked")
        private void grow() {
            long[] oldKeys = keys;
            Object[] oldValues = values;
            int n = oldKeys.length * 2;
            keys = new long[n];
            values = new Object[n];
            Arrays.fill(keys, EMPTY);
            mask = n - 1;
            size = 0;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldKeys[i] != EMPTY) put(oldKeys[i], (V) oldValues[i]);
            }
        }
    }

    /** A set of positions. */
    public static final class Set {
        private long[] keys;
        private int size, mask;

        public Set(int expected) {
            int n = sizeFor(expected);
            keys = new long[n];
            Arrays.fill(keys, EMPTY);
            mask = n - 1;
        }

        public boolean isEmpty() {
            return size == 0;
        }

        public boolean contains(long key) {
            for (int i = slot(key, mask); ; i = (i + 1) & mask) {
                long k = keys[i];
                if (k == key) return true;
                if (k == EMPTY) return false;
            }
        }

        /** True if it was not in already. */
        public boolean add(long key) {
            for (int i = slot(key, mask); ; i = (i + 1) & mask) {
                long k = keys[i];
                if (k == key) return false;
                if (k == EMPTY) {
                    keys[i] = key;
                    if (++size * 2 > keys.length) grow();
                    return true;
                }
            }
        }

        private void grow() {
            long[] old = keys;
            int n = old.length * 2;
            keys = new long[n];
            Arrays.fill(keys, EMPTY);
            mask = n - 1;
            size = 0;
            for (long k : old) {
                if (k != EMPTY) add(k);
            }
        }
    }
}
