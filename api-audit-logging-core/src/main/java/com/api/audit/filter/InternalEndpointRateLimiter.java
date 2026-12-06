package com.api.audit.filter;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A fixed-window rate limiter for the internal audit endpoint.
 *
 * <p><b>Why fixed window:</b> the endpoint is an operator tool, not a public API. A fixed window is
 * cheap, has no background thread and no dependency, and is accurate enough to stop a runaway script
 * or a credential being used to pull the audit table in a loop.
 *
 * <p><b>Why bounded:</b> the key includes the caller address, so an attacker could otherwise grow the
 * map without limit simply by connecting from many addresses. The map evicts the least recently used
 * caller once it reaches the configured maximum.
 *
 * <p>Thread-safe: every mutation happens under the map's own monitor.
 *
 * @author Puneet Swarup
 */
public class InternalEndpointRateLimiter {

  private final int requestsPerWindow;
  private final long windowMillis;
  private final Map<String, Window> windows;

  /**
   * Creates a limiter.
   *
   * @param requestsPerWindow requests allowed per window
   * @param windowMillis window length in milliseconds
   * @param maxTrackedCallers maximum number of callers held in memory
   */
  public InternalEndpointRateLimiter(
      int requestsPerWindow, long windowMillis, int maxTrackedCallers) {
    this.requestsPerWindow = Math.max(1, requestsPerWindow);
    this.windowMillis = Math.max(1, windowMillis);
    int capacity = Math.max(1, maxTrackedCallers);
    this.windows =
        new LinkedHashMap<>(16, 0.75f, true) {
          @Override
          protected boolean removeEldestEntry(Map.Entry<String, Window> eldest) {
            return size() > capacity;
          }
        };
  }

  /**
   * Records a request and reports whether it is allowed.
   *
   * @param key the caller identity (API key and address)
   * @param nowMillis the current time in milliseconds
   * @return {@code true} when the request may proceed
   */
  public synchronized boolean tryAcquire(String key, long nowMillis) {
    Window window = windows.get(key);
    if (window == null || nowMillis - window.startMillis >= windowMillis) {
      windows.put(key, new Window(nowMillis, 1));
      return true;
    }
    if (window.count >= requestsPerWindow) {
      return false;
    }
    window.count++;
    return true;
  }

  /**
   * Reports how long the caller should wait before retrying.
   *
   * @param key the caller identity
   * @param nowMillis the current time in milliseconds
   * @return seconds until the current window ends, at least 1
   */
  public synchronized long retryAfterSeconds(String key, long nowMillis) {
    Window window = windows.get(key);
    if (window == null) {
      return 1L;
    }
    long remainingMillis = windowMillis - (nowMillis - window.startMillis);
    return Math.max(1L, (remainingMillis + 999) / 1000);
  }

  /** Number of callers currently tracked, for tests and diagnostics. */
  synchronized int trackedCallers() {
    return windows.size();
  }

  private static final class Window {
    private final long startMillis;
    private int count;

    private Window(long startMillis, int count) {
      this.startMillis = startMillis;
      this.count = count;
    }
  }
}
