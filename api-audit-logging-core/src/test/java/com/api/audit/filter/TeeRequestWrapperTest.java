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
  @DisplayName("GIVEN a delegate that returns one byte at a time WHEN read THEN the capture matches")
  void shortReadsAreHandled() throws IOException {
    byte[] payload = "abcdefghij".getBytes(StandardCharsets.UTF_8);
    jakarta.servlet.ServletInputStream oneByteAtATime =
        new jakarta.servlet.ServletInputStream() {
          private int index;

          @Override
          public int read() {
            return index < payload.length ? payload[index++] & 0xff : -1;
          }

          @Override
          public int read(byte[] b, int off, int len) {
            if (index >= payload.length) {
              return -1;
            }
            b[off] = payload[index++];
            return 1;
          }

          @Override
          public boolean isFinished() {
            return index >= payload.length;
          }

          @Override
          public boolean isReady() {
            return true;
          }

          @Override
          public void setReadListener(jakarta.servlet.ReadListener readListener) {}
        };
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/upload") {
          @Override
          public jakarta.servlet.ServletInputStream getInputStream() {
            return oneByteAtATime;
          }
        };
    TeeRequestWrapper wrapper = new TeeRequestWrapper(request, 4);

    byte[] delivered = wrapper.getInputStream().readAllBytes();

    assertThat(new String(delivered, StandardCharsets.UTF_8)).isEqualTo("abcdefghij");
    assertThat(new String(wrapper.getCaptured(), StandardCharsets.UTF_8)).isEqualTo("abcd");
    assertThat(wrapper.isTruncated()).isTrue();
    assertThat(wrapper.getTotalRead()).isEqualTo(10);
  }

  @Test
  @DisplayName("GIVEN a non-zero offset WHEN read THEN the captured prefix starts at that offset")
  void readIntoAnOffsetBufferCapturesCorrectly() throws IOException {
    TeeRequestWrapper wrapper = new TeeRequestWrapper(requestWith("abcdef"), 8);
    byte[] target = new byte[8];

    int read = wrapper.getInputStream().read(target, 2, 6);

    assertThat(read).isEqualTo(6);
    assertThat(new String(target, 2, 6, StandardCharsets.UTF_8)).isEqualTo("abcdef");
    assertThat(new String(wrapper.getCaptured(), StandardCharsets.UTF_8)).isEqualTo("abcdef");
  }

  @Test
  @DisplayName("GIVEN a multi-byte body WHEN truncated THEN the cut is at a byte boundary")
  void truncationStopsAtAByteBoundary() throws IOException {
    TeeRequestWrapper wrapper = new TeeRequestWrapper(requestWith("caf\u00e9\u00e9"), 4);

    wrapper.getInputStream().readAllBytes();

    // 'c','a','f' then the first byte of the two-byte 'e-acute': a byte boundary, not a char boundary.
    assertThat(wrapper.getCaptured())
        .isEqualTo(new byte[] {'c', 'a', 'f', (byte) 0xC3});
    assertThat(wrapper.isTruncated()).isTrue();
  }

  @Test
  @DisplayName("GIVEN an ISO-8859-1 body WHEN the reader is used THEN it decodes with that charset")
  void readerUsesTheDeclaredEncoding() throws IOException {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/upload");
    request.setCharacterEncoding("ISO-8859-1");
    request.setContent("caf\u00e9".getBytes(StandardCharsets.ISO_8859_1));
    TeeRequestWrapper wrapper = new TeeRequestWrapper(request, 64);

    assertThat(wrapper.getReader().readLine()).isEqualTo("caf\u00e9");
  }

  @Test
  @DisplayName("GIVEN an unusable charset WHEN the reader is used THEN it falls back")
  void readerFallsBackOnAnInvalidCharset() throws IOException {
    MockHttpServletRequest request = requestWith("plain");
    request.setCharacterEncoding("not-a-charset");

    TeeRequestWrapper wrapper = new TeeRequestWrapper(request, 64);

    assertThat(wrapper.getReader().readLine()).isEqualTo("plain");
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
