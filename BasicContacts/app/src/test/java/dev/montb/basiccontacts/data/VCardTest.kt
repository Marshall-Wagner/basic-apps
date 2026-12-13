package dev.montb.basiccontacts.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for VCard's pure parse/escape helpers. No Android: the tests avoid the photo
 * path (the one place that touches android.util.Base64), so everything runs on the plain JVM.
 */
class VCardTest {

    @Test
    fun unfoldRejoinsFoldedContinuationLines() {
        // A value split across lines with a folded continuation (CRLF + a leading space) rejoins.
        assertEquals("EMAIL:alice@example.com", VCard.unfold("EMAIL:alice@exam\r\n ple.com"))
    }

    @Test
    fun unfoldNormalizesLineEndings() {
        assertEquals("A\nB", VCard.unfold("A\r\nB"))
    }

    @Test
    fun splitCardsReturnsEachCardBetweenBeginAndEnd() {
        val text = "BEGIN:VCARD\nFN:Alice\nEND:VCARD\nBEGIN:VCARD\nFN:Bob\nEND:VCARD\n"
        val cards = VCard.splitCards(text)
        assertEquals(2, cards.size)
        assertTrue(cards[0].contains("FN:Alice"))
        assertTrue(cards[1].contains("FN:Bob"))
    }

    @Test
    fun splitCardsIgnoresTextOutsideACard() {
        val text = "junk\nBEGIN:VCARD\nFN:Alice\nEND:VCARD\ntrailing junk\n"
        val cards = VCard.splitCards(text)
        assertEquals(1, cards.size)
        assertTrue(cards[0].contains("FN:Alice"))
    }

    @Test
    fun labelFromReadsTheTypeParameter() {
        assertEquals("Mobile", VCard.labelFrom("TEL;TYPE=CELL", "Home"))
        assertEquals("Work", VCard.labelFrom("TEL;TYPE=work", "Home"))
    }

    @Test
    fun labelFromFallsBackWhenNoTypePresent() {
        assertEquals("Home", VCard.labelFrom("TEL", "Home"))
    }

    @Test
    fun typeParamMapsLabelsToVcardTypes() {
        assertEquals("CELL", VCard.typeParam("Mobile"))
        assertEquals("WORK", VCard.typeParam("Work"))
        assertEquals("VOICE", VCard.typeParam("Other")) // unknown label -> generic VOICE
    }

    @Test
    fun escapeThenDecodeRoundTripsCommaSemicolonNewline() {
        val original = "a,b;c\nd"
        val escaped = VCard.escape(original)
        assertEquals("a\\,b\\;c\\nd", escaped)
        assertEquals(original, VCard.decode(escaped))
    }

    @Test
    fun escapeDoublesBackslashes() {
        assertEquals("a\\\\b", VCard.escape("a\\b"))
    }

    // --- vCard 2.1 and other exporters' files ---

    @Test
    fun aBackslashBeforeAnNRoundTripsInsteadOfBecomingANewline() {
        // "C:\new" exported as "C:\\new" used to import as "C:\" + newline + "ew".
        val original = "C:\\new"
        assertEquals(original, VCard.decode(VCard.escape(original)))
    }

    @Test
    fun quotedPrintableIsDecodedInItsCharset() {
        // 张三 as vCard 2.1 writes it: UTF-8 bytes in quoted-printable.
        assertEquals("张三", String(VCard.quotedPrintable("=E5=BC=A0=E4=B8=89"), Charsets.UTF_8))
        assertEquals("a=b", String(VCard.quotedPrintable("a=3Db"), Charsets.UTF_8))
    }

    @Test
    fun aQuotedPrintableSoftLineBreakJoinsTheNextLine() {
        val folded = "NOTE;ENCODING=QUOTED-PRINTABLE:first part=\nsecond part\nTEL:1"
        assertEquals("NOTE;ENCODING=QUOTED-PRINTABLE:first partsecond part\nTEL:1", VCard.unfold(folded))
    }

    @Test
    fun aGroupPrefixIsNotPartOfThePropertyName() {
        // iCloud / macOS write "item1.TEL"; it used to match nothing and the number was dropped.
        assertEquals("TEL", VCard.propertyName("item1.TEL;type=pref"))
        assertEquals("EMAIL", VCard.propertyName("item2.EMAIL;type=INTERNET"))
        assertEquals("TEL", VCard.propertyName("TEL;TYPE=CELL"))
    }

    @Test
    fun bareAndListedTypeParametersGiveTheLabel() {
        assertEquals("Home", VCard.labelFrom("TEL;HOME;VOICE", "Mobile"))       // vCard 2.1
        assertEquals("Work", VCard.labelFrom("TEL;type=VOICE,WORK", "Mobile"))
        assertEquals("Mobile", VCard.labelFrom("item1.TEL;type=pref", "Mobile")) // generic only
        assertEquals("Home", VCard.labelFrom("EMAIL;type=INTERNET", "Home"))
    }

    @Test
    fun nIsReadInTheOrderANameIsSaid() {
        assertEquals("John Doe", VCard.displayNameFromN("Doe;John;;;"))
        assertEquals("Dr. John Q Doe Jr.", VCard.displayNameFromN("Doe;John;Q;Dr.;Jr."))
        // An escaped ";" inside a part doesn't split it.
        assertEquals("A;B Doe", VCard.displayNameFromN("Doe;A\\;B;;;"))
    }
}
