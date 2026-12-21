/*
 * Copyright (c) 2026 Benny Bottema (ai-assisted). All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0, which is available at
 * http://www.eclipse.org/legal/epl-2.0.
 *
 * This Source Code may also be made available under the following Secondary
 * Licenses when the conditions for such availability set forth in the
 * Eclipse Public License v. 2.0 are satisfied: GNU General Public License,
 * version 2 with the GNU Classpath Exception, which is available at
 * https://www.gnu.org/software/classpath/license.html.
 *
 * SPDX-License-Identifier: EPL-2.0 OR GPL-2.0 WITH Classpath-exception-2.0
 */

package org.eclipse.angus.mail.smtp;

import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.URLName;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.angus.mail.smtp.SMTPPipeliningTest.Exchange;
import org.eclipse.angus.mail.smtp.SMTPPipeliningTest.GatedHandler;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** A peer withholding replies proves overlap without timing the sender. */
public class SMTPBdatPipeliningTest {
    @Test(timeout = 30000)
    public void testChunkWindowAndReuse() throws Exception {
        for (String mode : new String[]{"smtp", "starttls", "smtps"}) {
            boolean implicit = mode.equals("smtps");
            String prefix = implicit ? "mail.smtps" : "mail.smtp";
            ChunkHandler peer = new ChunkHandler(16, 39);
            try (Exchange e = new Exchange(1, implicit, peer)) {
                if (mode.equals("starttls")) {
                    peer.startTls = true;
                    e.properties.setProperty("mail.smtp.starttls.required", "true");
                }
                e.properties.setProperty(prefix + ".pipelining", "true");
                e.properties.setProperty(prefix + ".chunksize", "256");
                e.connect(null);
                prepare(e, peer, 256, 17);
                for (int i = 1; i <= 2; i++) {
                    e.send();
                    e.assertContent();
                    assertEquals(i, peer.commands.stream()
                            .filter("BDAT 17 LAST"::equals).count());
                    assertEquals("250 OK", e.transport.getLastServerResponse().trim());
                }
            }
        }
    }

    @Test(timeout = 20000)
    public void testByteWindowAndEmptyLast() throws Exception {
        int size = 512 * 1024;
        ChunkHandler peer = new ChunkHandler(2, 4);
        try (Exchange e = new Exchange(1, false, peer)) {
            e.properties.setProperty("mail.smtp.chunksize", String.valueOf(size));
            ObservedTransport transport = new ObservedTransport(e.session());
            e.connect(transport);
            prepare(e, peer, size, 0);
            e.send();
            e.assertContent();
            assertEquals(2, transport.highWater);
            assertEquals(0, transport.pending);
            assertTrue(peer.commands.contains("BDAT 0 LAST"));
        }
    }

    @Test(timeout = 20000)
    public void testSingleChunkWindowAndSequentialFallback() throws Exception {
        for (String mode : new String[]{"disabled", "unadvertised", "large"}) {
            boolean large = mode.equals("large");
            int size = large ? 512 * 1024 + 1 : 256;
            int[] envelopeGroups = large ? new int[]{2} : new int[]{1, 1};
            ChunkHandler peer = new ChunkHandler(1, 3, envelopeGroups);
            try (Exchange e = new Exchange(1, false, peer)) {
                if (mode.equals("unadvertised"))
                    peer.extensions.remove("PIPELINING");
                e.properties.setProperty("mail.smtp.pipelining",
                        String.valueOf(!mode.equals("disabled")));
                e.properties.setProperty("mail.smtp.chunksize", String.valueOf(size));
                ObservedTransport transport = new ObservedTransport(e.session());
                e.connect(transport);
                prepare(e, peer, size, 17);
                e.send();
                e.assertContent();
                assertEquals(1, transport.highWater);
                assertEquals(0, transport.pending);
            }
        }
    }

    @Test(timeout = 20000)
    public void testRejectedChunkPreventsLast() throws Exception {
        checkRejectedChunk("450 busy", 4);      // short group before LAST
        checkRejectedChunk("554 rejected", 20); // more chunks waiting to be sent
    }

    private void checkRejectedChunk(String failure, int chunks) throws Exception {
        ChunkHandler peer = new ChunkHandler(16, chunks);
        peer.rejection = failure;
        try (Exchange e = new Exchange(1, false, peer)) {
            e.properties.setProperty("mail.smtp.chunksize", "256");
            ObservedTransport transport = new ObservedTransport(e.session());
            e.connect(transport);
            prepare(e, peer, 256, 17);
            MessagingException ex = assertThrows(MessagingException.class, e::send);
            assertTrue(ex.getNextException().getMessage().contains(failure));
            assertFalse(transport.lastAttempted);
            assertFalse(transport.isConnected());
            assertEquals(Math.min(chunks, 16), peer.commands.stream()
                    .filter(s -> s.startsWith("BDAT ")).count());
            assertFalse(peer.commands.stream().anyMatch(s -> s.endsWith(" LAST")));
        }
    }

    @Test(timeout = 15000)
    public void testSlowMessageSourceDoesNotConsumeReadTimeout() throws Exception {
        try (Exchange e = new Exchange(1, 2)) {
            e.properties.setProperty("mail.smtp.timeout", "1000");
            prepareStream(e, () -> Thread.sleep(1200));
            e.send();
            assertEquals(250, e.transport.getLastReturnCode());
            assertTrue(e.handler.commands.contains("BDAT 2 LAST"));
        }
    }

    @Test(timeout = 15000)
    public void testMissingChunkReplyStillTimesOut() throws Exception {
        // Withhold replies beyond the sender's window.
        ChunkHandler peer = new ChunkHandler(17, 20);
        try (Exchange e = new Exchange(1, false, peer)) {
            e.properties.setProperty("mail.smtp.timeout", "1000");
            e.properties.setProperty("mail.smtp.chunksize", "256");
            e.connect(null);
            prepare(e, peer, 256, 17);
            Throwable failure = assertThrows(MessagingException.class, e::send);
            while (failure.getCause() != null)
                failure = failure.getCause();
            assertTrue(failure instanceof SocketTimeoutException);
            assertFalse(e.transport.isConnected());
            assertFalse(peer.commands.stream().anyMatch(s -> s.endsWith(" LAST")));
        }
    }

    @Test(timeout = 15000)
    public void testShutdownDuringNextChunkWrite() throws Exception {
        CountDownLatch replied = new CountDownLatch(1);
        GatedHandler peer = new GatedHandler(2, new int[]{2}) {
            @Override
            public void bdat(String line) throws IOException {
                readBdatMessage(256, false);
                println("421 Closing");
                replied.countDown();
            }
        };
        try (Exchange e = new Exchange(1, false, peer)) {
            ObservedTransport transport = prepareStream(e,
                    () -> assertTrue(replied.await(5, TimeUnit.SECONDS)));
            MessagingException ex = assertThrows(MessagingException.class, e::send);
            assertEquals(421, transport.getLastReturnCode());
            assertEquals("421 Closing", transport.getLastServerResponse().trim());
            assertTrue(ex.getNextException().getMessage().contains("421 Closing"));
            assertFalse(transport.lastAttempted);
            assertFalse(transport.isConnected());
        }
    }

    @Test(timeout = 15000)
    public void testMessageFailureClosesTransport() throws Exception {
        try (Exchange e = new Exchange(1, 2)) {
            MessagingException failure = new MessagingException("Cannot serialize message");
            ObservedTransport transport = prepareStream(e, () -> { throw failure; });
            assertSame(failure, assertThrows(MessagingException.class, e::send));
            // close() must not try to send QUIT on the aborted socket.
            transport.close();
            assertFalse(transport.lastAttempted);
        }
    }

    @FunctionalInterface
    private interface BetweenChunks {
        void run() throws InterruptedException, MessagingException;
    }

    private ObservedTransport prepareStream(Exchange e, BetweenChunks action)
            throws Exception {
        e.properties.setProperty("mail.smtp.chunksize", "256");
        ObservedTransport transport = new ObservedTransport(e.session());
        e.connect(transport);
        e.message = new MimeMessage(e.message) {
            @Override
            public void writeTo(OutputStream out, String[] ignore)
                    throws IOException, MessagingException {
                byte[] chunk = "x".repeat(256).getBytes(StandardCharsets.US_ASCII);
                out.write(chunk);
                try {
                    action.run();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IOException(ex);
                }
                out.write(chunk);
            }
        };
        return transport;
    }

    // Keep leading dots and choose the exact number of bytes in LAST.
    private void prepare(Exchange e, ChunkHandler peer, int size, int last) throws Exception {
        String header = "From: sender@example.com\r\nSubject: chunks\r\n\r\n";
        String line = ".sample data".repeat(6) + "\r\n";
        int body = peer.fullChunks * size + last - header.length() - 2;
        String content = header + line.repeat(body / line.length())
                + "x".repeat(body % line.length()) + "\r\n";
        e.message = new MimeMessage(e.session(), new ByteArrayInputStream(
                content.getBytes(StandardCharsets.US_ASCII)));
    }

    private static final class ChunkHandler extends GatedHandler {
        final int window;
        final int fullChunks;
        int chunks;
        int waiting;
        String rejection;

        ChunkHandler(int window, int fullChunks, int... groups) throws Exception {
            super(2, groups.length == 0 ? new int[]{2} : groups);
            this.window = window;
            this.fullChunks = fullChunks;
        }

        @Override
        public void bdat(String line) throws IOException {
            if (line.endsWith(" LAST")) {
                if (waiting != 0)
                    failure.set(new AssertionError("LAST before earlier replies"));
                chunks = 0;
                super.bdat(line);
                return;
            }
            readBdatMessage(Integer.parseInt(line.substring(5)), false);
            chunks++;
            waiting++;
            if (waiting == window || chunks == fullChunks) {
                for (int i = 0; i < waiting; i++) {
                    if (i == 1 && rejection != null)
                        println(rejection);
                    else
                        println("250-chunk\r\n250 accepted");
                }
                waiting = 0;
            }
        }
    }

    private static final class ObservedTransport extends SMTPTransport {
        int pending;
        int highWater;
        boolean lastAttempted;

        ObservedTransport(Session session) {
            super(session, new URLName("smtp://localhost"));
        }

        @Override
        protected boolean isPipeliningCompatible() {
            return true;
        }

        @Override
        protected void sendCommand(String cmd) throws MessagingException {
            if (cmd.startsWith("BDAT ")) {
                if (cmd.endsWith(" LAST")) {
                    lastAttempted = true;
                    assertEquals(0, pending);
                }
                highWater = Math.max(highWater, ++pending);
            }
            super.sendCommand(cmd);
        }

        @Override
        protected int readServerResponse() throws MessagingException {
            int code = super.readServerResponse();
            if (pending > 0)
                pending--;
            return code;
        }
    }
}
