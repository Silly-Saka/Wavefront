package wavefront.mc;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts the changes to playing sounds that are passed on to the audio library, and those left
 * out because nothing had changed. Read by the listening test.
 */
public final class AudioUpdates {
    private AudioUpdates() {}

    public static final AtomicLong passed = new AtomicLong();
    public static final AtomicLong skipped = new AtomicLong();
}
