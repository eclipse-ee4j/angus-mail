/*
 * Copyright (c) 2026 Contributors to the Eclipse Foundation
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

import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.angus.mail.test.TestServer;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Test that blind copy headers are not transmitted to the server.
 */
public final class SMTPBccTest {

    private volatile byte[] message;

    @Test
    public void testBccHeadersNotSentWithData() throws Exception {
        String sent = send(-1);
        assertFalse("Bcc was sent", sent.contains("hidden@example.com"));
        assertFalse("Resent-Bcc was sent", sent.contains("secret@example.com"));
        assertTrue("Resent-To was dropped", sent.contains("visible@example.com"));
    }

    @Test
    public void testBccHeadersNotSentWithBdat() throws Exception {
        String sent = send(128);
        assertFalse("Bcc was sent", sent.contains("hidden@example.com"));
        assertFalse("Resent-Bcc was sent", sent.contains("secret@example.com"));
        assertTrue("Resent-To was dropped", sent.contains("visible@example.com"));
    }

    /**
     * Send a message carrying Bcc and Resent-Bcc headers and return the
     * message data as the server received it.  A positive chunk size
     * selects the BDAT path instead of DATA.
     */
    private String send(int chunkSize) throws Exception {
        TestServer server = null;
        try {
            SMTPHandler handler = new SMTPHandler() {
                {
                    if (chunkSize > 0)
                        extensions.add("CHUNKING");
                }

                @Override
                protected void setMessage(byte[] msg) {
                    message = msg;
                }
            };
            server = new TestServer(handler);
            server.start();

            Properties properties = new Properties();
            properties.setProperty("mail.smtp.host", "localhost");
            properties.setProperty("mail.smtp.port",
                    String.valueOf(server.getPort()));
            if (chunkSize > 0)
                properties.setProperty("mail.smtp.chunksize",
                        String.valueOf(chunkSize));
            Session session = Session.getInstance(properties);

            Transport t = session.getTransport("smtp");
            try {
                MimeMessage msg = new MimeMessage(session);
                msg.setFrom("sender@example.com");
                msg.setRecipients(Message.RecipientType.TO, "joe@example.com");
                msg.setRecipients(Message.RecipientType.BCC,
                        "hidden@example.com");
                msg.setHeader("Resent-From", "resender@example.com");
                msg.setHeader("Resent-To", "visible@example.com");
                msg.setHeader("Resent-Bcc", "secret@example.com");
                msg.setSubject("test");
                msg.setText("test\r\n");
                t.connect();
                t.sendMessage(msg, new Address[]{
                        new InternetAddress("joe@example.com")});
            } finally {
                t.close();
            }
            if (message == null)
                fail("no message received");
            return new String(message, StandardCharsets.US_ASCII);
        } finally {
            if (server != null) {
                server.quit();
                server.interrupt();
                server.join();
            }
        }
    }
}
