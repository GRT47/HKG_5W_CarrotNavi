package android.os;

import java.io.Closeable;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;

/** Compile-only API 19 signatures. The device supplies the actual pipe. */
public class ParcelFileDescriptor implements Closeable {
    public static ParcelFileDescriptor[] createPipe() throws IOException {
        throw new UnsupportedOperationException();
    }

    public FileDescriptor getFileDescriptor() {
        throw new UnsupportedOperationException();
    }

    public void close() throws IOException {}

    public static class AutoCloseInputStream extends FileInputStream {
        public AutoCloseInputStream(ParcelFileDescriptor fd) {
            super(fd.getFileDescriptor());
        }
    }
}
