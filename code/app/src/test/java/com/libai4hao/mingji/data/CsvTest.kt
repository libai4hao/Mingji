// SPDX-FileCopyrightText: 2026 ybblab
// SPDX-License-Identifier: Apache-2.0

package com.libai4hao.mingji.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvTest {
    @Test fun formulaPrefixesAreNeutralized() {
        assertEquals("'=1+1", Csv.field("=1+1"))
        assertEquals("'+SUM(A1:A2)", Csv.field("+SUM(A1:A2)"))
        assertEquals("'-1+2", Csv.field("-1+2"))
        assertEquals("'@SUM(A1:A2)", Csv.field("@SUM(A1:A2)"))
    }

    @Test fun whitespaceAndControlPrefixesCannotHideFormulas() {
        assertEquals("'  =1+1", Csv.field("  =1+1"))
        assertEquals("'\t@SUM(A1:A2)", Csv.field("\t@SUM(A1:A2)"))
        assertEquals("\"'\r=1+1\"", Csv.field("\r=1+1"))
    }

    @Test fun unicodeSpacesCannotHideFormulas() {
        // Char.isWhitespace() does not cover the non-breaking space, which spreadsheets do trim.
        assertEquals("'\u00A0=SUM(A1:A2)", Csv.field("\u00A0=SUM(A1:A2)"))
        assertEquals("'\u3000=SUM(A1:A2)", Csv.field("\u3000=SUM(A1:A2)"))
    }

    @Test fun csvQuotingStillWorksAfterNeutralization() {
        assertEquals("\"'=SUM(A1:A2),x\"", Csv.field("=SUM(A1:A2),x"))
        assertEquals("\"a\"\"b,c\"", Csv.field("a\"b,c"))
        assertEquals("", Csv.field(null))
    }

    @Test fun numericValuesRemainNumeric() {
        assertEquals("-12", Csv.field(-12))
        assertEquals("3.5", Csv.field(3.5))
        assertEquals("true", Csv.field(true))
    }
}
