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

package org.eclipse.angus.mail.util;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.fail;

/**
 * Test the RFC 2047 "Q" decoder.
 */

public class QDecoderStreamTest {

    private static byte[] decode(byte[] in) throws Exception {
        InputStream q = new QDecoderStream(new ByteArrayInputStream(in));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        while ((c = q.read()) != -1)
            bos.write(c);
        q.close();
        return bos.toByteArray();
    }

    /**
     * A valid encoded atom decodes to the corresponding byte and an
     * underscore decodes to a space.
     */
    @Test
    public void testDecodeAtom() throws Exception {
        assertArrayEquals(new byte[]{'A', ' ', 'B'},
                decode(new byte[]{'=', '4', '1', '_', 'B'}));
    }

    /**
     * An atom starting with a '-' isn't an encoded atom.  It's reported as a
     * decoding error, like an atom with any other non hex digit, instead of
     * decoding to a negative value that read() reports as end of stream,
     * which drops the rest of the encoded word.
     */
    @Test
    public void testSignedAtom() throws Exception {
        byte[][] words = {
                {'a', '=', '-', '1', 'b'},
                {'a', '=', '-', '0', 'b'},
                {'a', '=', '-', '5', 'b'}
        };
        for (byte[] word : words) {
            try {
                byte[] out = decode(word);
                fail("decoded " + new String(word, StandardCharsets.ISO_8859_1)
                        + " to " + new String(out, StandardCharsets.ISO_8859_1));
            } catch (DecodingException ex) {
                // expected
            }
        }
    }
}
