package org.jesusos.wgprobe;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jesusos.wgprobe.Check.Reply;
import org.jesusos.wgprobe.Check.Scenario;
import org.jesusos.wgprobe.Check.Target;

/** Direct UDP test on the peer's inner address. Never asks Android's default resolver. */
final class Dns {
    final EnumMap<Target, Reply> replies = new EnumMap<>(Target.class);
    int timeoutsA;
    int noRoutesA;
    int timeoutsB;
    int noRoutesB;

    /** One DNS round per HTTP scenario. Keep both families visible on a partial failure. */
    boolean run(Scenario scenario, Function<Target, Reply> query) {
        timeoutsA = 0;
        noRoutesA = 0;
        timeoutsB = 0;
        noRoutesB = 0;
        for (Target target : Target.values()) {
            Reply reply = query.apply(target);
            boolean peerA = target.peerA();
            if (peerA && reply == Reply.TIMEOUT) timeoutsA++;
            if (peerA && reply == Reply.NO_ROUTE) noRoutesA++;
            if (!peerA && reply == Reply.TIMEOUT) timeoutsB++;
            if (!peerA && reply == Reply.NO_ROUTE) noRoutesB++;
            boolean expected;
            if (peerA && scenario == Scenario.DOWN_A) {
                expected = reply == Reply.TIMEOUT || reply == Reply.NO_ROUTE;
            } else if (!peerA && scenario == Scenario.DOWN_B) {
                // Only an immediate rejection counts. A timeout could be silent loss.
                expected = reply == Reply.NO_ROUTE;
            } else {
                expected = reply == Reply.OK;
            }
            replies.put(target, expected ? reply : Reply.ERROR);
        }
        // Both A families must agree on silent loss or immediate rejection.
        return !replies.containsValue(Reply.ERROR) && (timeoutsA == 0 || noRoutesA == 0);
    }

    static Reply check(InetAddress address, Predicate<Throwable> unreachable) {
        byte[] answer = address.getAddress();
        short type = (short) (answer.length == 4 ? 1 : 28);
        ByteBuffer wire = ByteBuffer.allocate(512);
        wire.putShort((short) ThreadLocalRandom.current().nextInt()).putShort((short) 0x0100);
        wire.putShort((short) 1).putShort((short) 0).putInt(0);
        wire.put((byte) 5).put(new byte[] {'p', 'r', 'o', 'b', 'e'});
        wire.put((byte) 7).put(new byte[] {'i', 'n', 'v', 'a', 'l', 'i', 'd'}).put((byte) 0);
        wire.putShort(type).putShort((short) 1);
        boolean sent = false;
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(1800);
            socket.connect(new InetSocketAddress(address, 53));
            socket.send(new DatagramPacket(wire.array(), wire.position(), address, 53));
            sent = true;
            DatagramPacket response = new DatagramPacket(new byte[512], 512);
            socket.receive(response);
            // Require the exact question, ID and authoritative answer from this peer.
            wire.putShort(2, (short) 0x8500).putShort(6, (short) 1);
            wire.putShort((short) 0xc00c).putShort(type).putShort((short) 1);
            wire.putInt(0).putShort((short) answer.length).put(answer);
            return response.getLength() == wire.position()
                            && Arrays.equals(wire.array(), response.getData())
                    ? Reply.OK
                    : Reply.ERROR;
        } catch (IOException | UncheckedIOException e) {
            return failure(e, sent, unreachable);
        }
    }

    static Reply failure(Throwable error, boolean sent, Predicate<Throwable> unreachable) {
        if (sent) {
            return error instanceof SocketTimeoutException ? Reply.TIMEOUT : Reply.ERROR;
        }
        // Android can wrap the connect errno in IOException and UncheckedIOException.
        for (int depth = 0; depth < 3 && error != null; depth++, error = error.getCause()) {
            if (error instanceof NoRouteToHostException || unreachable.test(error)) {
                return Reply.NO_ROUTE;
            }
        }
        return Reply.ERROR;
    }
}
