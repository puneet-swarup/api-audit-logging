package com.api.audit.filter;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A fixed-window rate limiter for the internal audit endpoint.
 *
 * <p><b>Why fixed window:</b> the endpoint is an operator tool, not a public API. A fixed window is
 * cheap, needs no background thread and no dependency, and is accurate enough to stop a runaway script
 * or a leaked key being used in a loop.
 *
 * <p><b>Why the map is bounded, and what happens when it fills:</b> the key is a client address, so an
 * attacker could otherwise grow the map without limit. Expired windows are swept first. If the map is
 * still full, a caller that is not already tracked is <em>refused</em> — evicting a live entry would
 * hand the attacker a way to reset another caller's counter simply by churning addresses.
 *
 * <p>Thread-safe: every mutation happens under the map's own monitor.
 *
 * @author Puneet Swarup
 */
public class InternalEndpointRateLimiter {

  private final int requestsPerWindow;
  private final long windowMillis;
  private final int maxTrackedCallers;
  private final Map<String, Window> windows = new LinkedHashMap<>(16, 0.75f, true);

  /**
   * Creates a limiter.
   *
   * @param requestsPerWindow requests allowed per window; at least 1
   * @param windowMillis window length in milliseconds; at least 1
   * @param maxTrackedCallers maximum number of callers held in memory; at least 1
   * @throws IllegalArgumentException if any value is not positive
   */
  public InternalEndpointRateLimiter(int requestsPerWindow, long windowMillis, int maxTrackedCallers) {
    if (requestsPerWindow < 1 || windowMillis < 1 || maxTrackedCallers < 1) {
      throw new IllegalArgumentException(
          "rate limit needs positive requests, window and maxTrackedCallers, got "
              + requestsPerWindow
              + "/"
              + windowMillis
              + "/"
              + maxTrackedCallers);
    }
    this.requestsPerWindow = requestsPerWindow;
    this.windowMillis = windowMillis;
    this.maxTrackedCallers = maxTrackedCallers;
  }

  /**
   * Records a request and reports whether it is allowed.
   *
   * @param key the caller identity
   * @param nowMillis the current time in milliseconds
   * @return {@code true} when the request may proceed
   */
  public synchronized boolean tryAcquire(String key, long nowMillis) {
    Window window = windows.get(key);
    if (window != null && nowMillis - window.startMillis >= windowMillis) {
      window = null;
    }
    if (window == null) {
      if (!makeRoom(nowMillis)) {
        return false;
      }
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

  /**
   * Sweeps expired windows, then reports whether a new caller may be tracked.
   *
   * @param nowMillis the current time in milliseconds
   * @return {@code true} when there is room for a new entry
   */
  private boolean makeRoom(long nowMillis) {
    if (windows.size() < maxTrackedCallers) {
      return true;
    }
    Iterator<Map.Entry<String, Window>> it = windows.entrySet().iterator();
    while (it.hasNext()) {
      if (nowMillis - it.next().getValue().startMillis >= windowMillis) {
        it.remove();
      }
    }
    return windows.size() < maxTrackedCallers;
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
