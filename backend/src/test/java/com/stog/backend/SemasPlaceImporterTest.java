package com.stog.backend;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class SemasPlaceImporterTest {
    @Test void quotedCommaEmbeddedNewlineAndDoubledQuoteAreParsedStreaming() throws Exception {
        SemasPlaceImporter.CsvReader csv=new SemasPlaceImporter.CsvReader(new StringReader("a,\"b,c\",\"line1\r\nline2\",\"say \"\"hi\"\"\"\r\n"));
        assertEquals(List.of("a","b,c","line1\nline2","say \"hi\""),csv.next());
        assertEquals(null,csv.next());
    }

    @Test void malformedAndBoundedRecordsAreRejected() {
        assertThrows(IOException.class,()->new SemasPlaceImporter.CsvReader(new StringReader("a,b\"c\n")).next());
        assertThrows(IOException.class,()->new SemasPlaceImporter.CsvReader(new StringReader("\"unterminated")).next());
        assertThrows(IOException.class,()->new SemasPlaceImporter.CsvReader(new StringReader("x".repeat(SemasPlaceImporter.FIELD_LIMIT+1)+"\n")).next());
    }

    /** 중분류 codes observed in the SEMAS 20260930 archive for the accepted 대분류 (I2, G2, R1, I1). */
    private static final List<String> ACCEPTED_MIDDLE_CODES=List.of(
        "I201","I202","I203","I204","I205","I206","I207","I210","I211","I212",
        "G202","G203","G204","G205","G206","G207","G208","G209","G210","G211","G212","G213","G214","G215","G216","G217","G218","G219","G220","G221","G222",
        "R102","R103","R104","I101","I102");

    @Test void everyObservedAcceptedMiddleCodeMapsToAFixedStogCategory() {
        for(String middle:ACCEPTED_MIDDLE_CODES){String category=SemasPlaceImporter.stogCategory(middle.substring(0,2),middle,middle+"99");assertTrue(SemasPlaceImporter.STOG_CATEGORIES.contains(category),middle+" -> "+category);}
        assertEquals("FOOD",SemasPlaceImporter.stogCategory("I2","I201","I20101"));
        assertEquals("CAFE",SemasPlaceImporter.stogCategory("I2","I212","I21201"));
        assertEquals("CAFE",SemasPlaceImporter.stogCategory("I2","I210","I21001"));
        assertEquals("BAR",SemasPlaceImporter.stogCategory("I2","I211","I21104"));
        assertEquals("STAY",SemasPlaceImporter.stogCategory("I1","I101","I10103"));
        assertEquals("CULTURE",SemasPlaceImporter.stogCategory("R1","R102","R10202"));
        assertEquals("ACTIVITY",SemasPlaceImporter.stogCategory("R1","R104","R10407"));
        assertEquals("CONVENIENCE",SemasPlaceImporter.stogCategory("G2","G204","G20405"));
        assertEquals("SHOPPING",SemasPlaceImporter.stogCategory("G2","G204","G20499"));
        assertEquals("SHOPPING",SemasPlaceImporter.stogCategory("G2","G299","G29999"));
    }

    @Test void excludedMajorCategoriesHaveNoStogCategory() {
        for(String major:List.of("L1","M1","N1","P1","Q1","S2",""))assertNull(SemasPlaceImporter.stogCategory(major,major+"01",major+"0101"));
        assertNull(SemasPlaceImporter.stogCategory(null,null,"I21201"));
    }
}
