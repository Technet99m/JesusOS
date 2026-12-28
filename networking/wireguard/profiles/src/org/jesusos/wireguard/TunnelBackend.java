package org.jesusos.wireguard;

/**
 * Privileged operations for one Android profile, implemented outside this library.
 *
 * <p>The controller calls these methods one at a time while holding its lock. They must not wait
 * for another thread that reports an event. Exceptions are treated as failures and their text is
 * discarded, because WireGuard errors can echo the configuration.
 */
public interface TunnelBackend {
    /** Reports from the backend, from any thread and even before {@link #start} returns. */
    interface Events {
        /**
         * The device is ready to carry packets. Report this once per attempt. The backend decides
         * what counts as ready, such as a completed handshake.
         */
        void online(TunnelPolicy.Attempt attempt);

        /** The attempt is over and the backend has already released its device. */
        void failed(TunnelPolicy.Attempt attempt);

        /** Payload bytes transferred since the previous report for this attempt. */
        void traffic(TunnelPolicy.Attempt attempt, long txBytes, long rxBytes);
    }

    /**
     * Atomically replace profile capture using the plan's effective prefixes, including both
     * address families for any default. An empty reservation set releases capture. Apply the DNS
     * mode: SYSTEM retains the system resolver, TUNNEL uses only the indicated owner's resolvers
     * without fallback, and BLOCK disables system DNS. If the plan cannot be enforced, throw and
     * leave the previous set in force.
     */
    void capture(TunnelPolicy.Capture plan);

    /**
     * Begin one independent WireGuard device with its own key, socket and counters. Configure every
     * peer in the profile on that same device. Copy the keys before returning. Outer packets to
     * peer endpoints must bypass capture. Before delivering each decrypted packet, verify its peer
     * and require {@link TunnelController#accepts} for this attempt and source address. On an
     * exception, no device may remain.
     */
    void start(TunnelPolicy.Attempt attempt, TunnelProfile profile, Events events);

    /**
     * Release the device for this attempt only. Do nothing if it is already gone. On an exception,
     * the controller keeps the routes reserved and calls again on the next request.
     */
    void stop(TunnelPolicy.Attempt attempt);
}
