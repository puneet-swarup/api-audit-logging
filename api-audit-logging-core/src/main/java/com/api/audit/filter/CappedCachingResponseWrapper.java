package com.api.audit.filter;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Response wrapper that copies at most {@code maxBytes} of the response body for auditing while
 * writing everything through to the client.
 *
 * <p><b>Why not {@code ContentCachingResponseWrapper}:</b> that wrapper buffers the entire response
 * in heap and only writes it back at the end of the request, so auditing a path that streams a large
 * file costs the full body in memory twice. This wrapper keeps a bounded copy for the audit record
 * and forwards every byte to the client immediately, so memory use is capped by {@code maxBytes}
 * regardless of response size.
 *
 * <p><b>Commit semantics:</b> bytes are forwarded as the application writes them. An application
 * calling {@code getWriter().flush()} or {@link #flushBuffer()} commits the response, as the servlet
 * specification requires. The wrapper's own drains — {@link #flushWriter()}, {@link
 * #getContentAsByteArray()} and the discard performed by {@code reset()} — never commit, so the filter
 * can read the body from its {@code finally} block even when the application failed part-way and the
 * container still has to render an error page.
 *
 * @author Puneet Swarup
 */
public class CappedCachingResponseWrapper extends HttpServletResponseWrapper {

  private final int maxBytes;
  private final ByteArrayOutputStream captured = new ByteArrayOutputStream();
  private CappedOutputStream outputStream;
  private PrintWriter writer;
  private Charset pinnedCharset;
  private long totalBytes;
  private boolean truncated;
  private boolean internalDrain;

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
    // Repeated calls must return the same writer, so the cache is checked before exclusivity.
    if (writer != null) {
      return writer;
    }
    if (outputStream != null) {
      throw new IllegalStateException("getOutputStream() has already been called on this response");
    }
    ensureCharsetDeclared();
    pinnedCharset = charset();
    writer =
        new PrintWriter(new OutputStreamWriter(new NonCommittingOutputStream(stream()), pinnedCharset), false);
    return writer;
  }

  @Override
  public void flushBuffer() throws IOException {
    flushWriter();
    if (outputStream != null) {
      outputStream.flush();
    }
    super.flushBuffer();
  }

  @Override
  public void resetBuffer() {
    super.resetBuffer();
    discardBufferedContent();
  }

  @Override
  public void reset() {
    super.reset();
    discardBufferedContent();
  }

  /**
   * Drains the character encoder into the capture without committing the response.
   *
   * <p>Call this before reading {@link #getContentAsByteArray()} and unconditionally at the end of a
   * request: a writer-based body stays inside the encoder's buffer until it is flushed, and failing to
   * flush would drop the body from both the record and the client.
   */
  public void flushWriter() {
    if (writer == null) {
      return;
    }
    internalDrain = true;
    try {
      writer.flush();
    } finally {
      internalDrain = false;
    }
  }

  /**
   * Returns the captured body bytes, never more than the configured maximum.
   *
   * @return the retained body prefix
   */
  public byte[] getContentAsByteArray() {
    flushWriter();
    return captured.toByteArray();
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

  /**
   * Returns the charset the response declares, defaulting to UTF-8.
   *
   * @return the charset used to encode the response body
   */
  public Charset charset() {
    if (pinnedCharset != null) {
      return pinnedCharset;
    }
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

  private ServletOutputStream stream() throws IOException {
    if (outputStream == null) {
      outputStream = new CappedOutputStream(super.getOutputStream());
    }
    return outputStream;
  }

  /**
   * Drops characters the encoder still holds without sending them to the client.
   *
   * <p>The encoder is drained into a muted stream rather than abandoned: a writer the application
   * still holds stays attached to the same stream, so later writes keep flowing to the client and keep
   * being captured, instead of disappearing or being delivered uncounted.
   */
  private void discardBufferedContent() {
    if (writer != null && outputStream != null) {
      outputStream.muted = true;
      internalDrain = true;
      try {
        writer.flush();
      } finally {
        internalDrain = false;
        outputStream.muted = false;
      }
    }
    captured.reset();
    totalBytes = 0;
    truncated = false;
    // pinnedCharset is deliberately kept: the encoder that will write the rest of this response is the
    // same one, so the record must keep decoding with the charset it is actually using.
  }

  /**
   * Declares UTF-8 when the response carries no charset.
   *
   * <p>Containers default {@code getCharacterEncoding()} to ISO-8859-1 rather than {@code null}, so
   * testing for null would never fire and every non-Latin-1 character would be written as {@code ?}.
   * The Content-Type header is what decides, so that is what is inspected.
   */
  private void ensureCharsetDeclared() {
    String contentType = getContentType();
    // Only override a declared Content-Type. With no Content-Type at all, leave the container's own
    // default alone: the encoder and the header then agree, which is what matters.
    if (contentType != null && !contentType.toLowerCase(Locale.ROOT).contains("charset=")) {
      super.setCharacterEncoding(StandardCharsets.UTF_8.name());
    }
  }

  /**
   * Delegating stream whose {@code flush()} and {@code close()} do not commit the response.
   *
   * <p>{@link OutputStreamWriter#flush()} calls {@code out.flush()}, which on a real response commits
   * it. Wrapping the capture stream in this adapter lets the writer drain its character buffer without
   * taking the commit decision away from the application.
   */
  private final class NonCommittingOutputStream extends OutputStream {

    private final ServletOutputStream delegate;

    private NonCommittingOutputStream(ServletOutputStream delegate) {
      this.delegate = delegate;
    }

    @Override
    public void write(int b) throws IOException {
      delegate.write(b);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      delegate.write(b, off, len);
    }

    @Override
    public void flush() throws IOException {
      // An application-initiated flush keeps its servlet meaning (push and commit). Only the drain
      // this wrapper performs internally is prevented from committing the response.
      if (!internalDrain) {
        delegate.flush();
      }
    }

    @Override
    public void close() {
      // The application does not own the response stream's lifecycle; the container does.
    }
  }

  /** Writes through to the client and keeps a bounded copy for the audit record. */
  private final class CappedOutputStream extends ServletOutputStream {

    private final ServletOutputStream delegate;
    private boolean muted;

    private CappedOutputStream(ServletOutputStream delegate) {
      this.delegate = delegate;
    }

    @Override
    public void write(int b) throws IOException {
      if (muted) {
        return;
      }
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
      if (muted) {
        return;
      }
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
      if (muted) {
        return;
      }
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
