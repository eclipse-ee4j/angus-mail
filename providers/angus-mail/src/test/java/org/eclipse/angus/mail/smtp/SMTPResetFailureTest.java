/*
 * Copyright (c) 2027 Benny Bottema (ai-assisted). All rights reserved.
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

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.eclipse.angus.mail.test.TestServer;
import org.junit.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** A failed RSET must not replace the server's rejection of the message. */
public class SMTPResetFailureTest {
    @Test(timeout = 15000)
    public void testResetTimeout() throws Exception {
        checkRejection(451, null);
    }

    @Test(timeout = 15000)
    public void testResetRefused() throws Exception {
        checkRejection(451, "500 cannot reset");
    }

    @Test(timeout = 15000)
    public void testSuccessfulResetAllowsReuse() throws Exception {
        checkRejection(451, "250 reset");
    }

    @Test(timeout = 15000)
    public void testServerShutdownNeedsNoReset() throws Exception {
        checkRejection(421, "250 reset");
    }

    private void checkRejection(int code, String resetReply) throws Exception {
        AtomicBoolean reset = new AtomicBoolean();
        String rejection = code + " message refused";
        TestServer server = new TestServer(new SMTPHandler() {
            @Override
            public void data() throws IOException {
                println("354 continue");
                readMessage();
                println(reset.get() ? "250 queued" : rejection);
            }

            @Override
            public void rset() throws IOException {
                reset.set(true);
                if (resetReply != null)
                    println(resetReply);
            }
        });
        server.start();
        try {
            Properties props = new Properties();
            props.setProperty("mail.host", "localhost");
            props.setProperty("mail.smtp.localhost", "localhost");
            props.setProperty("mail.smtp.timeout", "1000");
            Session session = Session.getInstance(props);
            MimeMessage message = new MimeMessage(session);
            message.setFrom("sender@example.com");
            message.setRecipients(Message.RecipientType.TO, "joe@example.com");
            message.setText("test");
            message.saveChanges();
            try (SMTPTransport transport = (SMTPTransport) session.getTransport("smtp")) {
                transport.connect("localhost", server.getPort(), null, null);
                transport.setReportSuccess(true);
                SMTPSendFailedException failure = assertThrows(SMTPSendFailedException.class,
                        () -> transport.sendMessage(message, message.getAllRecipients()));
                assertEquals(".", failure.getCommand());
                assertEquals(code, failure.getReturnCode());
                assertEquals(rejection, failure.getMessage().trim());
                assertEquals(code, transport.getLastReturnCode());
                assertEquals(rejection, transport.getLastServerResponse().trim());
                assertArrayEquals(message.getAllRecipients(), failure.getValidUnsentAddresses());
                assertTrue(failure.getNextException() instanceof SMTPAddressSucceededException);
                assertEquals(code != 421, reset.get());

                if (code == 421) {
                    assertFalse(transport.isConnected());
                } else if ("250 reset".equals(resetReply)) {
                    assertEquals(0, failure.getSuppressed().length);
                    transport.setReportSuccess(false);
                    transport.sendMessage(message, message.getAllRecipients());
                    assertEquals(250, transport.getLastReturnCode());
                } else {
                    assertFalse(transport.isConnected());
                    assertEquals(1, failure.getSuppressed().length);
                    Throwable cleanup = failure.getSuppressed()[0];
                    assertTrue(cleanup instanceof MessagingException);
                    if (resetReply == null)
                        assertTrue(cleanup.getCause() instanceof SocketTimeoutException);
                    else
                        assertEquals(resetReply, cleanup.getMessage().trim());
                }
            }
        } finally {
            server.quit();
            server.join(3000);
            assertFalse(server.isAlive());
        }
    }
}
