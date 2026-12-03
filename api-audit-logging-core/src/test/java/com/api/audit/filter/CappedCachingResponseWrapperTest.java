package com.api.audit.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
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
  @DisplayName("GIVEN a reset WHEN more bytes are written THEN only the new bytes are retained")
  void resetBufferClearsTheCapture() throws IOException {
    MockHttpServletResponse response = new MockHttpServletResponse();
    CappedCachingResponseWrapper wrapper = new CappedCachingResponseWrapper(response, 32);
    wrapper.getOutputStream().write("discarded".getBytes(StandardCharsets.UTF_8));

    wrapper.resetBuffer();
    wrapper.getOutputStream().write("kept".getBytes(StandardCharsets.UTF_8));

    assertThat(new String(wrapper.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo("kept");
    assertThat(wrapper.getContentSize()).isEqualTo(4);
    assertThat(wrapper.isTruncated()).isFalse();
  }
}
