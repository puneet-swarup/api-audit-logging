package com.api.audit.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class TeeRequestWrapperTest {

  private MockHttpServletRequest requestWith(String body) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/upload");
    request.setContent(body.getBytes(StandardCharsets.UTF_8));
    return request;
  }

  @Test
  @DisplayName("GIVEN a body under the cap WHEN read THEN it is captured and fully delivered")
  void bodyUnderCapIsCapturedAndDelivered() throws IOException {
    MockHttpServletRequest request = requestWith("hello");
    TeeRequestWrapper wrapper = new TeeRequestWrapper(request, 64);

    byte[] delivered = wrapper.getInputStream().readAllBytes();

    assertThat(new String(delivered, StandardCharsets.UTF_8)).isEqualTo("hello");
    assertThat(new String(wrapper.getCaptured(), StandardCharsets.UTF_8)).isEqualTo("hello");
    assertThat(wrapper.isTruncated()).isFalse();
    assertThat(wrapper.getTotalRead()).isEqualTo(5);
  }

  @Test
  @DisplayName("GIVEN a body over the cap WHEN read THEN only the prefix is kept, all is delivered")
  void bodyOverCapKeepsThePrefix() throws IOException {
    MockHttpServletRequest request = requestWith("0123456789ABCDEFGHIJ");
    TeeRequestWrapper wrapper = new TeeRequestWrapper(request, 10);

    byte[] delivered = wrapper.getInputStream().readAllBytes();

    assertThat(new String(delivered, StandardCharsets.UTF_8)).isEqualTo("0123456789ABCDEFGHIJ");
    assertThat(new String(wrapper.getCaptured(), StandardCharsets.UTF_8)).isEqualTo("0123456789");
    assertThat(wrapper.isTruncated()).isTrue();
    assertThat(wrapper.getTotalRead()).isEqualTo(20);
  }

  @Test
  @DisplayName("GIVEN the reader API WHEN read THEN the body is captured")
  void readerApiIsCaptured() throws IOException {
    TeeRequestWrapper wrapper = new TeeRequestWrapper(requestWith("reader-body"), 64);

    String line = wrapper.getReader().readLine();

    assertThat(line).isEqualTo("reader-body");
    assertThat(new String(wrapper.getCaptured(), StandardCharsets.UTF_8)).isEqualTo("reader-body");
  }

  @Test
  @DisplayName("GIVEN an unread body WHEN the capture is read THEN it is empty and not truncated")
  void unreadBodyCapturesNothing() {
    TeeRequestWrapper wrapper = new TeeRequestWrapper(requestWith("never-read"), 64);

    assertThat(wrapper.getCaptured()).isEmpty();
    assertThat(wrapper.isTruncated()).isFalse();
    assertThat(wrapper.getTotalRead()).isZero();
  }

  @Test
  @DisplayName("GIVEN a zero cap WHEN the body is read THEN nothing is kept but all is delivered")
  void zeroCapKeepsNothing() throws IOException {
    TeeRequestWrapper wrapper = new TeeRequestWrapper(requestWith("body"), 0);

    byte[] delivered = wrapper.getInputStream().readAllBytes();

    assertThat(new String(delivered, StandardCharsets.UTF_8)).isEqualTo("body");
    assertThat(wrapper.getCaptured()).isEmpty();
    assertThat(wrapper.isTruncated()).isTrue();
  }

  @Test
  @DisplayName("GIVEN a single-byte read WHEN the body is read THEN it is captured too")
  void singleByteReadsAreCaptured() throws IOException {
    TeeRequestWrapper wrapper = new TeeRequestWrapper(requestWith("ab"), 8);

    int first = wrapper.getInputStream().read();
    int second = wrapper.getInputStream().read();

    assertThat(first).isEqualTo('a');
    assertThat(second).isEqualTo('b');
    assertThat(new String(wrapper.getCaptured(), StandardCharsets.UTF_8)).isEqualTo("ab");
  }
}
