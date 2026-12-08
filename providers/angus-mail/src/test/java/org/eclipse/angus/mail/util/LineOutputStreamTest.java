/*
 * Copyright (c) 1997, 2023 Oracle and/or its affiliates. All rights reserved.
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

package org.eclipse.angus.mail.util;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * Test that a header line can't carry a line break of its own.
 */
public class LineOutputStreamTest {

    private static final Session session = Session.getInstance(new Properties());

    private static String writeln(String line, boolean allowutf8)
            throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        LineOutputStream los = new LineOutputStream(bos, allowutf8);
        los.writeln(line);
        los.flush();
        return new String(bos.toByteArray(), allowutf8 ?
                StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1);
    }

    private static void assertRejected(String line, boolean allowutf8) {
        try {
            writeln(line, allowutf8);
            fail("line break not rejected, allowutf8 " + allowutf8);
        } catch (IOException ex) {
            // expected
        }
    }

    /**
     * A line with no line break of its own is written followed by CRLF.
     */
    @Test
    public void testHeaderLine() throws Exception {
        assertEquals("Subject: test\r\n", writeln("Subject: test", false));
        assertEquals("Subject: test\r\n", writeln("Subject: test", true));
    }

    /**
     * A fold, the form InternetHeaders uses to join continuation lines,
     * is written unchanged.
     */
    @Test
    public void testFoldedHeaderLine() throws Exception {
        assertEquals("Subject: a\r\n b\r\n", writeln("Subject: a\r\n b", false));
        assertEquals("Subject: a\r\n\tb\r\n",
                writeln("Subject: a\r\n\tb", false));
        assertEquals("Subject: a\r\n b\r\n c\r\n",
                writeln("Subject: a\r\n b\r\n c", true));
    }

    /**
     * A CRLF that no whitespace follows ends the line, so the rest of the
     * value would become a header line of its own.
     */
    @Test
    public void testInjectedHeaderLine() {
        String line = "X-Note: v\r\nBcc: attacker@example.com";
        assertRejected(line, false);
        assertRejected(line, true);
    }

    /**
     * A bare CR or LF ends the line too.
     */
    @Test
    public void testBareLineBreak() {
        assertRejected("X-Note: v\nBcc: attacker@example.com", false);
        assertRejected("X-Note: v\nBcc: attacker@example.com", true);
        assertRejected("X-Note: v\rBcc: attacker@example.com", false);
        assertRejected("X-Note: v\rBcc: attacker@example.com", true);
    }

    /**
     * A trailing line break would write the blank line that ends the
     * headers.
     */
    @Test
    public void testTrailingLineBreak() {
        assertRejected("X-Note: v\r\n", false);
        assertRejected("X-Note: v\r\n", true);
    }

    /**
     * Without UTF-8 only the low byte of each char is written, so a char
     * whose low byte is a CR or LF ends the line as well.
     */
    @Test
    public void testLowByteLineBreak() throws Exception {
        assertRejected("X-Note: vĊBcc: attacker@example.com", false);
        // as UTF-8 the same char is two bytes, neither of them a line break
        assertEquals("X-Note: vĊBcc: attacker@example.com\r\n",
                writeln("X-Note: vĊBcc: attacker@example.com", true));
    }

    /**
     * A header value carrying a line break can't add a header to a written
     * message.
     */
    @Test
    public void testMessageHeaderInjection() throws Exception {
        MimeMessage m = new MimeMessage(session);
        m.setHeader("X-Note", "v\r\nBcc: attacker@example.com");
        m.setText("body");
        try {
            m.writeTo(new ByteArrayOutputStream());
            fail("injected header written");
        } catch (IOException ex) {
            // expected
        }
    }

    /**
     * A message whose headers hold only folds is still written.
     */
    @Test
    public void testMessageFoldedHeader() throws Exception {
        MimeMessage m = new MimeMessage(session);
        m.setHeader("X-Note", "v\r\n more");
        m.setText("body");
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        m.writeTo(bos);
        MimeMessage back = new MimeMessage(session,
                new ByteArrayInputStream(bos.toByteArray()));
        assertEquals("v\r\n more", back.getHeader("X-Note", null));
    }
}
