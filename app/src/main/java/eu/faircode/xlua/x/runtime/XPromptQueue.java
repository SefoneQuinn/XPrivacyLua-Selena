/*
    Runtime Selection - pending requests.

    The asking side (a hooked app process) blocks on a binder call into this app's command bridge.
    That binder thread parks here until the prompt activity answers, or until the deadline passes.
    One entry per token, always removed in a finally block, so a cancelled or timed out prompt can
    never leave a thread waiting.
 */

package eu.faircode.xlua.x.runtime;

import android.util.Log;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import eu.faircode.xlua.x.Str;
import eu.faircode.xlua.x.xlua.LibUtil;

public final class XPromptQueue {
    private static final String TAG = LibUtil.generateTag(XPromptQueue.class);

    public static final class Request {
        public final String token;
        public final String packageName;
        public final String hookId;
        public final long created;

        final CountDownLatch latch = new CountDownLatch(1);
        volatile boolean answered = false;
        volatile boolean allow = false;
        volatile int tier = 0;

        Request(String token, String packageName, String hookId) {
            this.token = token;
            this.packageName = packageName;
            this.hookId = hookId;
            this.created = System.currentTimeMillis();
        }
    }

    private static final Map<String, Request> PENDING = new ConcurrentHashMap<>();

    private XPromptQueue() { }

    public static Request create(String packageName, String hookId) {
        String token = UUID.randomUUID().toString();
        Request request = new Request(token, packageName, hookId);
        PENDING.put(token, request);
        Log.i(TAG, Str.fm("Prompt queued, Token=%s Pkg=%s Hook=%s Pending=%s",
                token, packageName, hookId, PENDING.size()));
        return request;
    }

    public static Request get(String token) {
        return Str.isEmpty(token) ? null : PENDING.get(token);
    }

    /** Called by the prompt activity. Safe to call twice; the second call is ignored. */
    public static boolean resolve(String token, boolean allow, int tier) {
        Request request = get(token);
        if (request == null) {
            Log.w(TAG, "Answer for an unknown or expired prompt, Token=" + token);
            return false;
        }

        synchronized (request) {
            if (request.answered) {
                Log.w(TAG, "Prompt already answered, Token=" + token);
                return false;
            }

            request.answered = true;
            request.allow = allow;
            request.tier = tier;
            request.latch.countDown();
        }

        Log.i(TAG, Str.fm("Prompt answered, Token=%s Allow=%s Tier=%s Pkg=%s Hook=%s",
                token, allow, tier, request.packageName, request.hookId));
        return true;
    }

    /** Blocks the calling (binder) thread until answered or timed out. Returns null on timeout. */
    public static Request await(String token, long timeoutMs) {
        Request request = get(token);
        if (request == null)
            return null;

        try {
            boolean done = request.latch.await(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
            if (!done) {
                Log.w(TAG, Str.fm("Prompt timed out after %sms, Token=%s Pkg=%s Hook=%s",
                        timeoutMs, token, request.packageName, request.hookId));
                return null;
            }

            return request;
        } catch (InterruptedException e) {
            Log.w(TAG, "Prompt wait interrupted, Token=" + token + " Error=" + e);
            return null;
        } finally {
            PENDING.remove(token);
        }
    }

    /** Give up on a request that could not even be shown (no permission, no activity, ...). */
    public static void abandon(String token, String reason) {
        if (PENDING.remove(token) != null)
            Log.w(TAG, "Prompt abandoned, Token=" + token + " Reason=" + reason);
    }

    public static int pending() {
        return PENDING.size();
    }
}
