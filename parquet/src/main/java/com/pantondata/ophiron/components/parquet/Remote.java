package com.pantondata.ophiron.components.parquet;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import org.apache.parquet.io.InputFile;
import org.apache.parquet.io.PositionOutputStream;
import org.apache.parquet.io.SeekableInputStream;

/** What the cloud stores share: files read by byte ranges, and files written in parts. */
final class Remote {

    private Remote() {}

    /** Bytes are fetched at least this many at a time (the footer, then whole column chunks, are read as one range each). */
    static final int READ_AHEAD = 1 << 20;

    /** A file uploaded in parts of this size (S3's least is 5 MB). */
    static final int PART = 8 << 20;

    /** A cloud file read by ranges: only the parts Parquet asks for (the footer, the columns read) are fetched. */
    abstract static class RangedFile implements InputFile {
        private final long length;

        RangedFile(long length) {
            this.length = length;
        }

        /** Reads len bytes from pos into b at off (fewer only at the end of the file). */
        abstract int read(long pos, byte[] b, int off, int len) throws IOException;

        @Override
        public long getLength() {
            return length;
        }

        @Override
        public SeekableInputStream newStream() {
            return new Stream();
        }

        private final class Stream extends SeekableInputStream {
            private long pos;
            private byte[] buf = new byte[0];
            private long bufStart;
            private int bufLen;

            @Override
            public long getPos() {
                return pos;
            }

            @Override
            public void seek(long newPos) {
                pos = newPos;
            }

            /** Bytes at pos, from the buffer, else from one ranged request of at least READ_AHEAD bytes. */
            private int fill(byte[] b, int off, int len) throws IOException {
                if (pos >= length) return -1;
                len = (int) Math.min(len, length - pos);
                if (pos >= bufStart && pos < bufStart + bufLen) {
                    int n = (int) Math.min(len, bufStart + bufLen - pos);
                    System.arraycopy(buf, (int) (pos - bufStart), b, off, n);
                    pos += n;
                    return n;
                }
                if (len >= READ_AHEAD) {
                    int n = readAll(pos, b, off, len);
                    pos += n;
                    return n;
                }
                int want = (int) Math.min(READ_AHEAD, length - pos);
                if (buf.length < want) buf = new byte[want];
                bufLen = readAll(pos, buf, 0, want);
                bufStart = pos;
                int n = Math.min(len, bufLen);
                System.arraycopy(buf, 0, b, off, n);
                pos += n;
                return n;
            }

            private int readAll(long at, byte[] b, int off, int len) throws IOException {
                int done = 0;
                while (done < len) {
                    int n = RangedFile.this.read(at + done, b, off + done, len - done);
                    if (n <= 0) break;
                    done += n;
                }
                return done;
            }

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return fill(one, 0, 1) <= 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len == 0) return 0;
                return fill(b, off, len);
            }

            @Override
            public void readFully(byte[] bytes) throws IOException {
                readFully(bytes, 0, bytes.length);
            }

            @Override
            public void readFully(byte[] bytes, int start, int len) throws IOException {
                int done = 0;
                while (done < len) {
                    int n = fill(bytes, start + done, len - done);
                    if (n < 0) throw new EOFException("Reached the end of the file with " + (len - done) + " bytes left to read");
                    done += n;
                }
            }

            @Override
            public int read(ByteBuffer to) throws IOException {
                int len = to.remaining();
                if (len == 0) return 0;
                byte[] tmp = new byte[len];
                int n = fill(tmp, 0, len);
                if (n > 0) to.put(tmp, 0, n);
                return n;
            }

            @Override
            public void readFully(ByteBuffer to) throws IOException {
                int len = to.remaining();
                byte[] tmp = new byte[len];
                readFully(tmp, 0, len);
                to.put(tmp);
            }

            @Override
            public void close() {
                buf = new byte[0];
            }
        }
    }

    /**
     * A file uploaded in parts as rows come in: a part is sent every PART bytes; a file that stays under one part is
     * sent whole when it is closed. Closing completes the upload; after {@link #abort()} closing does nothing.
     */
    abstract static class PartStream extends PositionOutputStream {
        /** The part being filled: grows up to PART, so the many files of a partitioned write stay small in memory. */
        private byte[] part = new byte[64 << 10];
        private int used;
        private long pos;
        private int parts;
        private boolean closed;
        private boolean aborted;

        /** Sends part number n (from 1). */
        abstract void sendPart(int n, byte[] data, int len) throws IOException;

        /** Completes a file sent in parts. */
        abstract void complete(int parts) throws IOException;

        /** Sends a small file whole. */
        abstract void sendWhole(byte[] data, int len) throws IOException;

        /** Drops what was sent of a file being sent in parts. */
        abstract void cancel(int parts);

        @Override
        public long getPos() {
            return pos;
        }

        @Override
        public void write(int b) throws IOException {
            room();
            part[used++] = (byte) b;
            pos++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                room();
                int n = Math.min(len, part.length - used);
                System.arraycopy(b, off, part, used, n);
                used += n;
                off += n;
                len -= n;
                pos += n;
            }
        }

        /** Room in the part: it grows until it is a whole part, which is then sent. */
        private void room() throws IOException {
            if (used < part.length) return;
            if (part.length < PART) {
                part = java.util.Arrays.copyOf(part, Math.min(PART, part.length * 2));
                return;
            }
            flushPart();
        }

        private void flushPart() throws IOException {
            check();
            sendPart(++parts, part, used);
            used = 0;
        }

        private void check() throws IOException {
            if (closed || aborted) throw new IOException("The file was closed or dropped already.");
        }

        void abort() {
            if (closed || aborted) return;
            aborted = true;
            if (parts > 0) cancel(parts);
        }

        @Override
        public void close() throws IOException {
            if (closed || aborted) return;
            if (parts == 0) {
                sendWhole(part, used);
            } else {
                if (used > 0) sendPart(++parts, part, used);
                complete(parts);
            }
            closed = true;
        }
    }

    /** An Upload whose stream is a PartStream. */
    abstract static class PartUpload implements Store.Upload {
        private final String path;
        private PartStream stream;
        private boolean aborted;

        PartUpload(String path) {
            this.path = path;
        }

        abstract PartStream open() throws IOException;

        @Override
        public PositionOutputStream create(long blockSizeHint) throws IOException {
            return createOrOverwrite(blockSizeHint);
        }

        @Override
        public PositionOutputStream createOrOverwrite(long blockSizeHint) throws IOException {
            if (aborted) throw new IOException("The file " + path + " was dropped.");
            stream = open();
            return stream;
        }

        @Override
        public boolean supportsBlockSize() {
            return false;
        }

        @Override
        public long defaultBlockSize() {
            return 128L << 20;
        }

        @Override
        public String getPath() {
            return path;
        }

        @Override
        public void abort() {
            aborted = true;
            if (stream != null) stream.abort();
        }
    }
}
