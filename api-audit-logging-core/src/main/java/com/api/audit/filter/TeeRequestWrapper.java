package com.api.audit.filter;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Request wrapper that copies a bounded prefix of the body while the application reads it.
 *
 * <p><b>Why:</b> a body whose length is not declared (chunked transfer encoding, HTTP/2 without
 * {@code Content-Length}) or that is larger than {@code capture.max-body-size} used to be skipped
 * entirely, so the audit record lost the body. Buffering it in full is not an option — the client
 * controls the size. This wrapper instead copies at most {@code maxBytes} as the bytes flow past, so
 * the record keeps a useful prefix, the application still receives the complete body, and heap use is
 * bounded by {@code maxBytes}.
 *
 * <p><b>What it cannot do:</b> if the application never reads the body, nothing is captured. The
 * capture is therefore a prefix of what was read, not necessarily of what was sent.
 *
 * @author Puneet Swarup
 */
public class TeeRequestWrapper extends HttpServletRequestWrapper {

  private final int maxBytes;
  private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
  private ServletInputStream stream;
  private long totalRead;
  private boolean truncated;

  /**
   * Creates the wrapper.
   *
   * @param request the request to wrap
   * @param maxBytes the maximum number of body bytes retained for auditing
   */
  public TeeRequestWrapper(HttpServletRequest request, int maxBytes) {
    super(request);
    this.maxBytes = Math.max(0, maxBytes);
  }

  @Override
  public ServletInputStream getInputStream() throws IOException {
    if (stream == null) {
      stream = new TeeServletInputStream(super.getInputStream());
    }
    return stream;
  }

  @Override
  public BufferedReader getReader() throws IOException {
    // Match what the container would have used: the declared encoding, or the servlet default when
    // none is declared. A client controls the charset parameter, so an unusable value falls back
    // instead of throwing an unchecked exception out of a method declared throws IOException.
    String encoding = getCharacterEncoding();
    Charset charset = StandardCharsets.ISO_8859_1;
    if (encoding != null) {
      try {
        charset = Charset.forName(encoding);
      } catch (RuntimeException ex) {
        charset = StandardCharsets.ISO_8859_1;
      }
    }
    return new BufferedReader(new InputStreamReader(getInputStream(), charset));
  }

  /**
   * Returns the cap this wrapper was created with.
   *
   * @return the maximum number of retained body bytes
   */
  public int getMaxBytes() {
    return maxBytes;
  }

  /**
   * Returns the retained body prefix, at most {@code maxBytes}.
   *
   * @return the captured bytes
   */
  public byte[] getCaptured() {
    return captured.toByteArray();
  }

  /**
   * Returns how many body bytes the application has read so far.
   *
   * @return the number of bytes read from the underlying stream
   */
  public long getTotalRead() {
    return totalRead;
  }

  /**
   * Returns whether more bytes were read than could be retained.
   *
   * @return {@code true} when the body exceeded {@code maxBytes}
   */
  public boolean isTruncated() {
    return truncated;
  }

  /** Reads through to the application while copying a bounded prefix. */
  private final class TeeServletInputStream extends ServletInputStream {

    private final ServletInputStream delegate;

    private TeeServletInputStream(ServletInputStream delegate) {
      this.delegate = delegate;
    }

    @Override
    public int read() throws IOException {
      int value = delegate.read();
      if (value == -1) {
        return value;
      }
      totalRead++;
      if (captured.size() < maxBytes) {
        captured.write(value);
      } else {
        truncated = true;
      }
      return value;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      int read = delegate.read(b, off, len);
      if (read <= 0) {
        return read;
      }
      totalRead += read;
      int room = maxBytes - captured.size();
      if (room > 0) {
        captured.write(b, off, Math.min(room, read));
      }
      if (read > room) {
        truncated = true;
      }
      return read;
    }

    @Override
    public int available() throws IOException {
      return delegate.available();
    }

    @Override
    public void close() throws IOException {
      delegate.close();
    }

    @Override
    public boolean isFinished() {
      return delegate.isFinished();
    }

    @Override
    public boolean isReady() {
      return delegate.isReady();
    }

    @Override
    public void setReadListener(ReadListener readListener) {
      delegate.setReadListener(readListener);
    }
  }
}
