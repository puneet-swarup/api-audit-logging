package com.api.audit.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

class CappedCachingResponseWrapperTest {

  @Test
  @DisplayName("GIVEN a body under the cap WHEN written THEN it is captured in full and passed through")
  void bodyUnderCapIsCapturedAndForwarded() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);

    wrapper.getOutputStream().write("hello".getBytes(StandardCharsets.UTF_8));

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("hello");
    assertThat(wrapper.isTruncated()).isFalse();
    assertThat(wrapper.getContentSize()).isEqualTo(5);
    assertThat(response.getContentAsByteArray()).hasSize(5);
  }

  @Test
  @DisplayName("GIVEN a body over the cap WHEN written THEN the client gets it all and the copy is capped")
  void bodyOverCapIsTruncatedButFullyForwarded() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 10);
    byte[] body = "0123456789ABCDEFGHIJ".getBytes(StandardCharsets.UTF_8);

    wrapper.getOutputStream().write(body);

    assertThat(wrapper.getContentAsByteArray()).hasSize(10);
    assertThat(wrapper.isTruncated()).isTrue();
    assertThat(wrapper.getContentSize()).isEqualTo(20);
    assertThat(response.getContentAsByteArray()).isEqualTo(body);
  }

  @Test
  @DisplayName("GIVEN writes straddling the cap WHEN written THEN exactly the cap is retained")
  void writesAcrossTheBoundaryRetainExactlyTheCap() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 8);

    wrapper.getOutputStream().write("abcd".getBytes(StandardCharsets.UTF_8));
    wrapper.getOutputStream().write("efghijkl".getBytes(StandardCharsets.UTF_8));

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("abcdefgh");
    assertThat(wrapper.isTruncated()).isTrue();
    assertThat(response.getContentAsByteArray()).hasSize(12);
  }

  @Test
  @DisplayName("GIVEN the writer API WHEN text is written THEN it is captured and forwarded")
  void writerApiIsCapturedAndForwarded() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 128);

    wrapper.getWriter().write("{\"ok\":true}");
    wrapper.flushBuffer();

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("{\"ok\":true}");
    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("{\"ok\":true}");
  }

  @Test
  @DisplayName("GIVEN a zero cap WHEN a body is written THEN nothing is retained but all is forwarded")
  void zeroCapRetainsNothing() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 0);

    wrapper.getOutputStream().write("body".getBytes(StandardCharsets.UTF_8));

    assertThat(wrapper.getContentAsByteArray()).isEmpty();
    assertThat(wrapper.isTruncated()).isTrue();
    assertThat(response.getContentAsByteArray()).hasSize(4);
  }

  @Test
  @DisplayName("GIVEN getWriter was used WHEN getOutputStream is called THEN it fails like the servlet API")
  void mixingWriterAndStreamIsRejected() throws IOException {
    CappedCachingResponseWrapper wrapper =
        new CappedCachingResponseWrapper(new MockHttpServletResponse(), 16);
    wrapper.getWriter();

    assertThatThrownBy(wrapper::getOutputStream).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("GIVEN getWriter is called twice WHEN used THEN both calls return the same writer")
  void repeatedGetWriterReturnsTheSameWriter() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);

    PrintWriter first = wrapper.getWriter();
    PrintWriter second = wrapper.getWriter();
    second.write("ok");

    assertThat(second).isSameAs(first);
    wrapper.flushWriter();
    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("ok");
    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("ok");
  }

  @Test
  @DisplayName("GIVEN a writer WHEN the capture is read without an explicit flush THEN it is complete")
  void captureIsCompleteWithoutExplicitFlush() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);
    wrapper.getWriter().write("0123456789ABCDEFGHIJ");

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("0123456789ABCDEFGHIJ");
  }

  @Test
  @DisplayName("GIVEN a charset-less text response WHEN written THEN UTF-8 is declared on the response")
  void charsetIsDeclaredWhenTheApplicationDidNotSetOne() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    response.setContentType("text/plain");
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);

    wrapper.getWriter().write("caf\u00e9");
    wrapper.flushWriter();

    assertThat(response.getCharacterEncoding()).isEqualToIgnoringCase("UTF-8");
    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("caf\u00e9");
    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("caf\u00e9");
  }

  @Test
  @DisplayName("GIVEN getOutputStream was used WHEN getWriter is called THEN it fails")
  void streamThenWriterIsRejected() throws IOException {
    CappedCachingResponseWrapper wrapper =
        new CappedCachingResponseWrapper(new MockHttpServletResponse(), 16);
    wrapper.getOutputStream();

    assertThatThrownBy(wrapper::getWriter).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("GIVEN a zero cap WHEN a single byte is written THEN it is still flagged truncated")
  void zeroCapWithSingleByteWriteIsTruncated() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 0);

    wrapper.getOutputStream().write('x');

    assertThat(wrapper.getContentAsByteArray()).isEmpty();
    assertThat(wrapper.isTruncated()).isTrue();
    assertThat(response.getContentAsByteArray()).hasSize(1);
  }

  @Test
  @DisplayName("GIVEN a writer body WHEN the capture is read THEN the response is not committed")
  void readingTheCaptureDoesNotCommitTheResponse() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);
    wrapper.getWriter().write("partial");

    wrapper.getContentAsByteArray();

    assertThat(response.isCommitted()).isFalse();

    wrapper.flushBuffer();

    assertThat(response.isCommitted()).isTrue();
  }

  @Test
  @DisplayName("GIVEN a writer body WHEN reset twice THEN neither reset commits and only new text remains")
  void repeatedResetIsAllowedAndKeepsOnlyNewText() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);
    PrintWriter writer = wrapper.getWriter();

    writer.write("first");
    wrapper.reset();
    assertThat(response.isCommitted()).isFalse();
    writer.write("second");
    wrapper.reset();
    assertThat(response.isCommitted()).isFalse();
    writer.write("third");
    wrapper.flushWriter();

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("third");
    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("third");
  }

  @Test
  @DisplayName("GIVEN a writer body WHEN resetBuffer is called THEN it does not commit and drops old text")
  void writerResetBufferDoesNotCommit() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);
    PrintWriter writer = wrapper.getWriter();
    writer.write("discarded");

    wrapper.resetBuffer();
    assertThat(response.isCommitted()).isFalse();
    writer.write("kept");
    wrapper.flushWriter();

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("kept");
    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("kept");
  }

  @Test
  @DisplayName("GIVEN non-ASCII text written after a reset THEN the record decodes with the encoder charset")
  void nonAsciiAfterResetDecodesWithTheEncoderCharset() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    response.setContentType("application/json");
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);
    PrintWriter writer = wrapper.getWriter();
    writer.write("before");

    wrapper.reset();
    writer.write("caf\u00e9 \u0928\u092e\u0938\u094d\u0924\u0947");
    wrapper.flushWriter();

    assertThat(new String(wrapper.getContentAsByteArray(), wrapper.charset()))
        .isEqualTo("caf\u00e9 \u0928\u092e\u0938\u094d\u0924\u0947");
  }

  @Test
  @DisplayName("GIVEN a writer body WHEN the response is reset THEN pending characters are discarded")
  void resetDiscardsPendingWriterCharacters() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);
    wrapper.getWriter().write("discarded");

    wrapper.reset();
    assertThat(response.isCommitted()).isFalse();
    wrapper.setStatus(409);
    wrapper.getWriter().write("kept");
    wrapper.flushWriter();

    assertThat(response.getStatus()).isEqualTo(409);

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("kept");
    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("kept");
  }

  @Test
  @DisplayName("GIVEN a writer held across a reset WHEN written THEN only post-reset text is delivered")
  void staleWriterAfterResetDeliversOnlyNewText() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);
    PrintWriter writer = wrapper.getWriter();
    writer.write("secret");

    wrapper.reset();
    assertThat(response.isCommitted()).isFalse();
    writer.write("public");
    writer.flush();

    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("public");
    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("public");
  }

  @Test
  @DisplayName("GIVEN the application flushes the writer WHEN flushed THEN bytes are pushed and committed")
  void applicationFlushPushesAndCommits() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 64);
    PrintWriter writer = wrapper.getWriter();
    writer.write("streamed");

    writer.flush();

    assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("streamed");
    assertThat(response.isCommitted()).isTrue();
    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8))
        .isEqualTo("streamed");
  }

  @Test
  @DisplayName("GIVEN a reset() WHEN more bytes are written THEN the discarded body is not captured")
  void resetClearsTheCapture() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 32);
    wrapper.getOutputStream().write("discarded".getBytes(StandardCharsets.UTF_8));

    wrapper.reset();
    wrapper.getOutputStream().write("kept".getBytes(StandardCharsets.UTF_8));

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("kept");
  }

  @Test
  @DisplayName("GIVEN a reset WHEN more bytes are written THEN only the new bytes are retained")
  void resetBufferClearsTheCapture() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 32);
    wrapper.getOutputStream().write("discarded".getBytes(StandardCharsets.UTF_8));

    wrapper.resetBuffer();
    assertThat(response.isCommitted()).isFalse();
    wrapper.getOutputStream().write("kept".getBytes(StandardCharsets.UTF_8));

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("kept");
    assertThat(wrapper.getContentSize()).isEqualTo(4);
    assertThat(wrapper.isTruncated()).isFalse();
  }
}
