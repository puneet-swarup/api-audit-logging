package com.api.audit.filter;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Response wrapper that copies at most {@code maxBytes} of the response body for auditing while
 * writing everything through to the client.
 *
 * <p><b>Why not {@code ContentCachingResponseWrapper}:</b> that wrapper buffers the entire response
 * in heap and only writes it back at the end of the request, so auditing a path that streams a large
 * file costs the full body in memory twice. This wrapper keeps a bounded copy for the audit record
 * and forwards every byte to the client immediately, so memory use is capped by {@code maxBytes}
 * regardless of response size, and a client starts receiving bytes as soon as the application writes
 * them.
 *
 * <p><b>What it changes:</b> the response is committed as it is written rather than at the end of the
 * request. Nothing in the audit path needs to rewrite a response, so that is safe here, and it
 * matches the behaviour of an unwrapped response more closely than buffering did.
 *
 * @author Puneet Swarup
 */
public class CappedCachingResponseWrapper extends HttpServletResponseWrapper {

  private final int maxBytes;
  private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
  private ServletOutputStream outputStream;
  private PrintWriter writer;
  private long totalBytes;
  private boolean truncated;

  /**
   * Creates the wrapper.
   *
   * @param response the response to wrap; never {@code null}
   * @param maxBytes the maximum number of body bytes retained for auditing
   */
  public CappedCachingResponseWrapper(HttpServletResponse response, int maxBytes) {
    super(response);
    this.maxBytes = Math.max(0, maxBytes);
  }

  @Override
  public ServletOutputStream getOutputStream() throws IOException {
    if (writer != null) {
      throw new IllegalStateException("getWriter() has already been called on this response");
    }
    return stream();
  }

  @Override
  public PrintWriter getWriter() throws IOException {
    // The servlet contract requires repeated getWriter() calls to return the same writer, so the
    // cached instance is returned before the exclusivity check runs.
    if (writer != null) {
      return writer;
    }
    if (outputStream != null) {
      throw new IllegalStateException("getOutputStream() has already been called on this response");
    }
    if (getCharacterEncoding() == null) {
      // Keep the bytes and the Content-Type charset in agreement; the container would have done
      // this for its own writer.
      super.setCharacterEncoding(StandardCharsets.UTF_8.name());
    }
    writer = new PrintWriter(new OutputStreamWriter(stream(), charset()), false);
    return writer;
  }

  private ServletOutputStream stream() throws IOException {
    if (outputStream == null) {
      outputStream = new CappedOutputStream(super.getOutputStream());
    }
    return outputStream;
  }

  @Override
  public void flushBuffer() throws IOException {
    if (writer != null) {
      writer.flush();
    }
    if (outputStream != null) {
      outputStream.flush();
    }
    super.flushBuffer();
  }

  @Override
  public void resetBuffer() {
    captured.reset();
    totalBytes = 0;
    truncated = false;
    super.resetBuffer();
  }

  @Override
  public void reset() {
    captured.reset();
    totalBytes = 0;
    truncated = false;
    super.reset();
  }

  /**
   * Returns the captured body bytes, never more than the configured maximum.
   *
   * @return the retained body prefix
   */
  public byte[] getContentAsByteArray() {
    // A PrintWriter buffers up to several kilobytes inside its OutputStreamWriter, so the capture is
    // incomplete until the writer is flushed. Flushing here keeps the record faithful without the
    // caller having to know which API the application used.
    if (writer != null) {
      writer.flush();
    }
    return captured.toByteArray();
  }

  /**
   * Returns the total number of body bytes written, including any that were not retained.
   *
   * @return the total response body size in bytes
   */
  public long getContentSize() {
    return totalBytes;
  }

  /**
   * Returns whether the body exceeded the retained maximum.
   *
   * @return {@code true} when part of the body was not retained
   */
  public boolean isTruncated() {
    return truncated;
  }

  private Charset charset() {
    String encoding = getCharacterEncoding();
    if (encoding == null) {
      return StandardCharsets.UTF_8;
    }
    try {
      return Charset.forName(encoding);
    } catch (RuntimeException ex) {
      return StandardCharsets.UTF_8;
    }
  }

  /** Writes through to the client and keeps a bounded copy for the audit record. */
  private final class CappedOutputStream extends ServletOutputStream {

    private final ServletOutputStream delegate;

    private CappedOutputStream(ServletOutputStream delegate) {
      this.delegate = delegate;
    }

    @Override
    public void write(int b) throws IOException {
      delegate.write(b);
      totalBytes++;
      if (captured.size() < maxBytes) {
        captured.write(b);
      } else {
        truncated = true;
      }
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      delegate.write(b, off, len);
      totalBytes += len;
      int room = maxBytes - captured.size();
      if (room > 0) {
        captured.write(b, off, Math.min(room, len));
      }
      if (len > room) {
        truncated = true;
      }
    }

    @Override
    public void flush() throws IOException {
      delegate.flush();
    }

    @Override
    public void close() throws IOException {
      delegate.close();
    }

    @Override
    public boolean isReady() {
      return delegate.isReady();
    }

    @Override
    public void setWriteListener(WriteListener writeListener) {
      delegate.setWriteListener(writeListener);
    }
  }
}
