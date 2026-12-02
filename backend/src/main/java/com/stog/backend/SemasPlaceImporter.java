package com.stog.backend;

import java.io.IOException;
import java.io.PushbackReader;
import java.io.Reader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.UUID;

/** Source-specific, bounded SEMAS CSV importer for the common Place table (V6 columns plus V9 enrichment). */
final class SemasPlaceImporter {
    static final String SOURCE_TYPE = "SEMAS_STORE";
    /** V26: one row per shop name and road address stays visible (photo first, then the newest store number); see the migration. */
    private static final String CLEAR_DUPLICATES = "UPDATE place SET duplicate_of=NULL WHERE source_type='" + SOURCE_TYPE + "' AND duplicate_of IS NOT NULL";
    private static final String MARK_DUPLICATES = "WITH ranked AS (SELECT p.id,first_value(p.id) OVER same AS keep,row_number() OVER same AS position FROM place p "
        + "WHERE p.source_type='" + SOURCE_TYPE + "' AND p.road_address IS NOT NULL AND p.normalized_name IS NOT NULL WINDOW same AS (PARTITION BY p.normalized_name,p.road_address "
        + "ORDER BY EXISTS (SELECT 1 FROM place_image i WHERE i.place_id=p.id) DESC,p.source_key DESC)) "
        + "UPDATE place p SET duplicate_of=r.keep FROM ranked r WHERE p.id=r.id AND r.position>1";
    static final int BATCH_SIZE = 500;
    static final int FIELD_LIMIT = 8_192;
    static final int RECORD_LIMIT = 32_768;
    static final List<String> HEADER = List.of(
        "상가업소번호","상호명","지점명","상권업종대분류코드","상권업종대분류명","상권업종중분류코드","상권업종중분류명",
        "상권업종소분류코드","상권업종소분류명","표준산업분류코드","표준산업분류명","시도코드","시도명","시군구코드",
        "시군구명","행정동코드","행정동명","법정동코드","법정동명","지번코드","대지구분코드","대지구분명","지번본번지",
        "지번부번지","지번주소","도로명코드","도로명","건물본번지","건물부번지","건물관리번호","건물명","도로명주소",
        "구우편번호","신우편번호","동정보","층정보","호정보","경도","위도");
    /** Fixed STOG category codes; must match V9 place_stog_category_code. */
    static final Set<String> STOG_CATEGORIES = Set.of("FOOD","CAFE","BAR","STAY","CULTURE","ACTIVITY","SHOPPING","CONVENIENCE");
    /** Accepted SEMAS 대분류 codes (I2 음식, G2 소매, R1 예술·스포츠, I1 숙박) and the fallback for any 중분류 not overridden below. */
    static final Map<String, String> MAJOR_FALLBACK = Map.of("I2","FOOD","G2","SHOPPING","R1","ACTIVITY","I1","STAY");
    /** 중분류 overrides: I211 주점, I212 비알코올, R102 도서관·사적지, G206 음료, G207 담배, G214 연료 소매. */
    static final Map<String, String> MIDDLE_OVERRIDE = Map.of("I211","BAR","I212","CAFE","R102","CULTURE","G206","CONVENIENCE","G207","CONVENIENCE","G214","CONVENIENCE");
    /** 소분류 overrides: I21001 빵/도넛, I21008 아이스크림/빙수, G20404 슈퍼마켓, G20405 편의점. */
    static final Map<String, String> MINOR_OVERRIDE = Map.of("I21001","CAFE","I21008","CAFE","G20404","CONVENIENCE","G20405","CONVENIENCE");
    private static final Pattern SNAPSHOT = Pattern.compile("[0-9A-Za-z_-]{1,20}");

    /** Returns the STOG category, or null when the 대분류 is outside the accepted travel scope. */
    static String stogCategory(String majorCode, String middleCode, String minorCode) {
        String fallback = majorCode == null ? null : MAJOR_FALLBACK.get(majorCode);
        if (fallback == null) return null;
        String minor = minorCode == null ? null : MINOR_OVERRIDE.get(minorCode);
        if (minor != null) return minor;
        return middleCode == null ? fallback : MIDDLE_OVERRIDE.getOrDefault(middleCode, fallback);
    }

    ImportReport importCsv(Connection connection, Reader input, String entryName, String snapshot, int maximumRows) throws ImportFailure {
        if (maximumRows < 0) throw new IllegalArgumentException("maximumRows must be nonnegative");
        if (snapshot == null || !SNAPSHOT.matcher(snapshot).matches()) throw new IllegalArgumentException("snapshot must be 1..20 safe characters");
        boolean originalAutoCommit;
        try { originalAutoCommit = connection.getAutoCommit(); connection.setAutoCommit(false); }
        catch (SQLException exception) { throw new ImportFailure("DATABASE", 0, exception); }
        int accepted = 0, excluded = 0, recordNumber = 1;
        try {
            createStage(connection);
            CsvReader csv = new CsvReader(input);
            List<String> header = csv.next();
            if (header == null) throw new InvalidRow("EMPTY_FILE", 1);
            if (!header.isEmpty() && header.get(0).startsWith("\ufeff")) header.set(0, header.get(0).substring(1));
            if (!HEADER.equals(header)) throw new InvalidRow("INVALID_HEADER", 1);
            try (PreparedStatement stage = connection.prepareStatement("INSERT INTO semas_place_stage(stage_id,source_key,name,normalized_name,category,normalized_category,region_label,normalized_region_label,address,road_address,latitude,longitude,branch_name,source_category_code,stog_category,sido_code,sigungu_code,sigungu_name) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                int pending = 0;
                while (maximumRows == 0 || accepted < maximumRows) {
                    List<String> row = csv.next();
                    if (row == null) break;
                    recordNumber++;
                    Mapped mapped = map(row, recordNumber);
                    if (mapped == null) { excluded++; continue; }
                    bind(stage, mapped); stage.addBatch(); pending++; accepted++;
                    if (pending == BATCH_SIZE) { stage.executeBatch(); pending = 0; }
                }
                if (pending > 0) stage.executeBatch();
            }
            long existing = scalar(connection, "SELECT count(*) FROM semas_place_stage s JOIN place p ON p.source_type='" + SOURCE_TYPE + "' AND p.source_key=s.source_key");
            long branchRows = scalar(connection, "SELECT count(*) FROM semas_place_stage WHERE branch_name IS NOT NULL");
            long categoryCodes = scalar(connection, "SELECT count(DISTINCT source_category_code) FROM semas_place_stage");
            long reviewGroups = scalar(connection, "SELECT count(*) FROM (SELECT normalized_name,COALESCE(address,''),COALESCE(road_address,''),latitude,longitude FROM semas_place_stage GROUP BY 1,2,3,4,5 HAVING count(*)>1) d");
            int affected;
            try (PreparedStatement upsert = connection.prepareStatement("INSERT INTO place(id,source_type,source_key,name,normalized_name,category,normalized_category,region_label,normalized_region_label,address,road_address,description,latitude,longitude,branch_name,source_category_code,stog_category,sido_code,sigungu_code,sigungu_name,source_snapshot) SELECT stage_id,'" + SOURCE_TYPE + "',source_key,name,normalized_name,category,normalized_category,region_label,normalized_region_label,address,road_address,NULL,latitude,longitude,branch_name,source_category_code,stog_category,sido_code,sigungu_code,sigungu_name,? FROM semas_place_stage ON CONFLICT (source_type,source_key) WHERE source_type IS NOT NULL AND source_key IS NOT NULL DO UPDATE SET name=EXCLUDED.name,normalized_name=EXCLUDED.normalized_name,category=EXCLUDED.category,normalized_category=EXCLUDED.normalized_category,region_label=EXCLUDED.region_label,normalized_region_label=EXCLUDED.normalized_region_label,address=EXCLUDED.address,road_address=EXCLUDED.road_address,description=NULL,latitude=EXCLUDED.latitude,longitude=EXCLUDED.longitude,branch_name=EXCLUDED.branch_name,source_category_code=EXCLUDED.source_category_code,stog_category=EXCLUDED.stog_category,sido_code=EXCLUDED.sido_code,sigungu_code=EXCLUDED.sigungu_code,sigungu_name=EXCLUDED.sigungu_name,source_snapshot=EXCLUDED.source_snapshot")) {
                upsert.setString(1, snapshot);
                affected = upsert.executeUpdate();
            }
            if (affected != accepted) throw new SQLException("Unexpected upsert count");
            try (PreparedStatement reset = connection.prepareStatement(CLEAR_DUPLICATES); PreparedStatement mark = connection.prepareStatement(MARK_DUPLICATES)) {
                reset.executeUpdate(); mark.executeUpdate();
            }
            connection.commit();
            return new ImportReport(entryName, accepted, excluded, accepted - existing, existing, branchRows, categoryCodes, reviewGroups);
        } catch (InvalidRow exception) {
            rollback(connection); throw new ImportFailure(exception.reason, exception.rowNumber, exception);
        } catch (IOException exception) {
            rollback(connection); throw new ImportFailure("INVALID_CSV", recordNumber + 1, exception);
        } catch (SQLException exception) {
            rollback(connection);
            String reason = "DATABASE";
            if ("23505".equals(exception.getSQLState())) reason = "DUPLICATE_SOURCE_KEY";
            throw new ImportFailure(reason, recordNumber, exception);
        } finally {
            try { connection.setAutoCommit(originalAutoCommit); } catch (SQLException ignored) { }
        }
    }

    private static void createStage(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TEMP TABLE semas_place_stage(stage_id uuid NOT NULL,source_key varchar(200) PRIMARY KEY,name varchar(200) NOT NULL,normalized_name varchar(200) NOT NULL,category varchar(100) NOT NULL,normalized_category varchar(100) NOT NULL,region_label varchar(100) NOT NULL,normalized_region_label varchar(100) NOT NULL,address varchar(300),road_address varchar(300),latitude numeric(9,6) NOT NULL,longitude numeric(10,6) NOT NULL,branch_name varchar(200),source_category_code varchar(20) NOT NULL,stog_category varchar(32) NOT NULL,sido_code varchar(10),sigungu_code varchar(10),sigungu_name varchar(100)) ON COMMIT DROP");
        }
    }

    private static Mapped map(List<String> row, int rowNumber) throws InvalidRow {
        if (row.size() != HEADER.size()) throw new InvalidRow("INVALID_COLUMN_COUNT", rowNumber);
        String majorCode = optional(row.get(3), 20, "INVALID_MAJOR_CATEGORY_CODE", rowNumber);
        String middleCode = optional(row.get(5), 20, "INVALID_MIDDLE_CATEGORY_CODE", rowNumber);
        String categoryCode = required(row.get(7), 20, "INVALID_CATEGORY_CODE", rowNumber);
        String stogCategory = stogCategory(majorCode, middleCode, categoryCode);
        if (stogCategory == null) return null;
        String sourceKey = required(row.get(0), 200, "INVALID_SOURCE_KEY", rowNumber);
        String name = required(row.get(1), 200, "INVALID_NAME", rowNumber);
        String branch = optional(row.get(2), 200, "INVALID_BRANCH", rowNumber);
        String category = required(row.get(8), 100, "INVALID_CATEGORY", rowNumber);
        String region = required(row.get(12), 100, "INVALID_REGION", rowNumber);
        String sidoCode = optional(row.get(11), 10, "INVALID_SIDO_CODE", rowNumber);
        String sigunguCode = optional(row.get(13), 10, "INVALID_SIGUNGU_CODE", rowNumber);
        String sigunguName = optional(row.get(14), 100, "INVALID_SIGUNGU_NAME", rowNumber);
        String address = optional(row.get(24), 300, "INVALID_ADDRESS", rowNumber);
        String road = optional(row.get(31), 300, "INVALID_ROAD_ADDRESS", rowNumber);
        BigDecimal longitude = coordinate(row.get(37), -180, 180, "INVALID_LONGITUDE", rowNumber);
        BigDecimal latitude = coordinate(row.get(38), -90, 90, "INVALID_LATITUDE", rowNumber);
        return new Mapped(UUID.randomUUID(), sourceKey, name, searchKey(name), category, searchKey(category), region,
            searchKey(region), address, road, latitude, longitude, branch, categoryCode, stogCategory, sidoCode, sigunguCode, sigunguName);
    }

    private static String required(String raw, int maximum, String reason, int row) throws InvalidRow {
        String value = display(raw, maximum, reason, row); if (value == null) throw new InvalidRow(reason, row); return value;
    }
    private static String optional(String raw, int maximum, String reason, int row) throws InvalidRow {
        String value = trimUnicode(Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFC));
        if (value.isEmpty()) return null;
        if (value.codePointCount(0, value.length()) > maximum || value.codePoints().anyMatch(Character::isISOControl)) throw new InvalidRow(reason, row);
        return value;
    }
    private static String display(String raw, int maximum, String reason, int row) throws InvalidRow { return optional(raw, maximum, reason, row); }
    private static String trimUnicode(String value) {
        int start = 0, end = value.length();
        while (start < end && whitespace(value.codePointAt(start))) start += Character.charCount(value.codePointAt(start));
        while (end > start && whitespace(value.codePointBefore(end))) end -= Character.charCount(value.codePointBefore(end));
        return value.substring(start, end);
    }
    static String searchKey(String display) {
        String lower = display.toLowerCase(Locale.ROOT); StringBuilder result = new StringBuilder(lower.length()); boolean spaced = false;
        for (int offset = 0; offset < lower.length();) { int cp = lower.codePointAt(offset); offset += Character.charCount(cp); if (whitespace(cp)) spaced = true; else { if (spaced && result.length() > 0) result.append(' '); result.appendCodePoint(cp); spaced = false; } }
        return result.toString();
    }
    private static boolean whitespace(int cp) { return Character.isWhitespace(cp) || Character.isSpaceChar(cp); }
    private static BigDecimal coordinate(String raw, int minimum, int maximum, String reason, int row) throws InvalidRow {
        String value = trimUnicode(raw == null ? "" : raw); if (value.isEmpty()) throw new InvalidRow(reason, row);
        try { BigDecimal decimal = new BigDecimal(value); if (decimal.compareTo(BigDecimal.valueOf(minimum)) < 0 || decimal.compareTo(BigDecimal.valueOf(maximum)) > 0) throw new InvalidRow(reason, row); return decimal.setScale(6, RoundingMode.HALF_UP); }
        catch (NumberFormatException exception) { throw new InvalidRow(reason, row); }
    }
    private static void bind(PreparedStatement statement, Mapped row) throws SQLException {
        statement.setObject(1,row.id);statement.setString(2,row.sourceKey);statement.setString(3,row.name);statement.setString(4,row.normalizedName);statement.setString(5,row.category);statement.setString(6,row.normalizedCategory);statement.setString(7,row.region);statement.setString(8,row.normalizedRegion);statement.setString(9,row.address);statement.setString(10,row.roadAddress);statement.setBigDecimal(11,row.latitude);statement.setBigDecimal(12,row.longitude);statement.setString(13,row.branchName);statement.setString(14,row.categoryCode);statement.setString(15,row.stogCategory);statement.setString(16,row.sidoCode);statement.setString(17,row.sigunguCode);statement.setString(18,row.sigunguName);
    }
    private static long scalar(Connection connection, String sql) throws SQLException { try (Statement statement=connection.createStatement(); ResultSet result=statement.executeQuery(sql)) { result.next(); return result.getLong(1); } }
    private static void rollback(Connection connection) { try { connection.rollback(); } catch (SQLException ignored) { } }

    record ImportReport(String entryName,long rows,long excluded,long inserted,long updated,long nonblankBranches,long distinctCategoryCodes,long reviewDuplicateGroups) {}
    static final class ImportFailure extends Exception {
        private final String reason; private final int rowNumber;
        ImportFailure(String reason,int rowNumber,Throwable cause){super("SEMAS import failed: "+reason,cause);this.reason=reason;this.rowNumber=rowNumber;}
        String reason(){return reason;} int rowNumber(){return rowNumber;}
    }
    private record Mapped(UUID id,String sourceKey,String name,String normalizedName,String category,String normalizedCategory,String region,String normalizedRegion,String address,String roadAddress,BigDecimal latitude,BigDecimal longitude,String branchName,String categoryCode,String stogCategory,String sidoCode,String sigunguCode,String sigunguName) {}
    private static final class InvalidRow extends Exception { final String reason; final int rowNumber; InvalidRow(String reason,int rowNumber){this.reason=reason;this.rowNumber=rowNumber;} }

    static final class CsvReader {
        private final PushbackReader reader;
        CsvReader(Reader reader){this.reader=new PushbackReader(reader,1);}
        List<String> next() throws IOException {
            ArrayList<String> fields=new ArrayList<>();StringBuilder field=new StringBuilder();boolean quoted=false,afterQuote=false,started=false;int record=0;
            while(true){int read=reader.read();if(read<0){if(!started&&fields.isEmpty()&&field.isEmpty())return null;if(quoted)throw new IOException("Unterminated quoted field");fields.add(field.toString());return fields;}char c=(char)read;started=true;record++;if(record>RECORD_LIMIT)throw new IOException("Record too large");
                if(quoted){if(c=='"'){int next=reader.read();if(next=='"'){field.append('"');record++;}else{quoted=false;afterQuote=true;if(next>=0)reader.unread(next);}}else{field.append(c=='\r'?normalizeCr():c);checkField(field);}continue;}
                if(afterQuote){if(c==','){fields.add(field.toString());field.setLength(0);afterQuote=false;continue;}if(c=='\n'||c=='\r'){if(c=='\r')consumeLf();fields.add(field.toString());return fields;}throw new IOException("Unexpected character after quote");}
                if(c=='"'){if(field.length()!=0)throw new IOException("Quote inside unquoted field");quoted=true;continue;}
                if(c==','){fields.add(field.toString());field.setLength(0);continue;}
                if(c=='\n'||c=='\r'){if(c=='\r')consumeLf();fields.add(field.toString());return fields;}
                field.append(c);checkField(field);
            }
        }
        private char normalizeCr() throws IOException { int next=reader.read();if(next!='\n'&&next>=0)reader.unread(next);return '\n'; }
        private void consumeLf() throws IOException { int next=reader.read();if(next!='\n'&&next>=0)reader.unread(next); }
        private static void checkField(StringBuilder field) throws IOException { if(field.length()>FIELD_LIMIT)throw new IOException("Field too large"); }
    }
}
