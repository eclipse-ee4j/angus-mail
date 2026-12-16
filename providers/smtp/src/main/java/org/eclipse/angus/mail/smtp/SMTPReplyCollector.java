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

import org.eclipse.angus.mail.util.LineInputStream;
import org.eclipse.angus.mail.util.SocketFetcher;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;

/**
 * Collects complete envelope or BDAT replies while channel writes make progress.
 * Only the sending thread calls this object, including its input callback.
 * The transport invokes subclass callbacks outside the I/O pump.
 */
final class SMTPReplyCollector implements SocketFetcher.Connection.Input {
    static final int MAX_COMMANDS = 32;
    static final int MAX_COMMAND_BYTES = 32 * 1024;
    private static final int MAX_REPLY_BYTES = 1024 * 1024;
    private static final int MAX_QUEUED_REPLY_BYTES = 4 * 1024 * 1024;

    private final SocketFetcher.Connection connection;
    private final InputStream input;
    private final ArrayDeque<Reply> replies = new ArrayDeque<>(MAX_COMMANDS);
    private final ByteArrayOutputStream line = new ByteArrayOutputStream(128);
    private final StringBuilder text = new StringBuilder(100);
    private final byte[] buffer = new byte[8192];
    private IOException failure;
    private int pending;
    private int code;
    private int replyBytes;
    private int queuedBytes;

    SMTPReplyCollector(SocketFetcher.Connection connection, InputStream input) {
        this.connection = connection;
        this.input = input;
    }

    void reserve(int count) {
        if (count < 1 || count > MAX_COMMANDS || pending != 0 || !replies.isEmpty())
            throw new IllegalStateException("Invalid SMTP reply reservation");
        pending = count;
        connection.setInputHandler(this);
    }

    // Reserve one reply at a time because the message is streamed.
    void reserveChunk() {
        int count = outstanding();
        if (count >= MAX_COMMANDS)
            throw new IllegalStateException("Too many outstanding SMTP replies");
        if (count == 0)
            connection.setInputHandler(this);
        pending++;
    }

    // A reply still counts against the window until the transport checks it.
    int outstanding() {
        return pending + queued();
    }

    int queued() {
        return replies.size();
    }

    Reply take() throws IOException, InterruptedException {
        if (replies.isEmpty()) {
            if (failure != null)
                throw failure;
            try {
                connection.awaitInput(this);
            } catch (IOException ex) {
                fail(ex);
                if (replies.isEmpty())
                    throw failure;
            }
        }
        Reply reply = replies.remove();
        queuedBytes -= reply.bytes;
        return reply;
    }

    IOException getFailure() {
        return failure;
    }

    @Override
    public boolean hasReply() {
        return !replies.isEmpty();
    }

    @Override
    public void readAvailable() throws IOException {
        try {
            int ready;
            while ((ready = input.available()) > 0) {
                int count = input.read(buffer, 0, Math.min(ready, buffer.length));
                if (count < 0)
                    throw new EOFException("[EOF]");
                for (int i = 0; i < count; i++) {
                    replyBytes++;
                    if (replyBytes > MAX_REPLY_BYTES ||
                            queuedBytes > MAX_QUEUED_REPLY_BYTES - replyBytes)
                        throw new IOException("SMTP reply limit exceeded");
                    line.write(buffer[i]);
                    if (buffer[i] == '\n')
                        completeLine();
                }
            }
        } catch (IOException ex) {
            fail(ex);
            throw ex;
        }
    }

    private void completeLine() throws IOException {
        // Keep LineInputStream's existing byte/UTF-8 decoding policy.
        String value = new LineInputStream(new ByteArrayInputStream(
                line.toByteArray())).readLine();
        line.reset();
        text.append(value).append('\n');
        if (pending == 0 || value.length() < 3 || value.charAt(0) < '2' ||
                value.charAt(0) > '5' || value.charAt(1) < '0' ||
                value.charAt(1) > '9' || value.charAt(2) < '0' ||
                value.charAt(2) > '9' || (value.length() > 3 &&
                value.charAt(3) != ' ' && value.charAt(3) != '-'))
            throw new IOException("Malformed SMTP reply: " + text);
        int next = Integer.parseInt(value.substring(0, 3));
        if (code != 0 && next != code)
            throw new IOException("Inconsistent SMTP reply: " + text);
        code = next;
        if (value.length() == 3 || value.charAt(3) == ' ') {
            Reply reply = new Reply(code, text.toString(), replyBytes);
            pending--;
            code = 0;
            text.setLength(0);
            replyBytes = 0;
            // Queue 421 before aborting so a failed write can still report it.
            replies.add(reply);
            queuedBytes += reply.bytes;
            if (reply.code == 421)
                throw new IOException(reply.text);
        }
    }

    private void fail(IOException ex) {
        if (failure == null)
            failure = ex;
        connection.abort(ex);
    }

    void finish(boolean complete, Throwable cause) {
        connection.setInputHandler(null);
        if (!complete)
            connection.abort(cause);
    }

    static final class Reply {
        final int code;
        final String text;
        final int bytes;

        Reply(int code, String text, int bytes) {
            this.code = code;
            this.text = text;
            this.bytes = bytes;
        }
    }
}
