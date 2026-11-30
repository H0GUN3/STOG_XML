package com.stog.backend;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlaceCursorCodecTest {
    private static final Instant NOW=Instant.parse("2026-10-06T00:00:00Z");
    private static final UUID USER=UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER=UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID PLACE=UUID.fromString("00000000-0000-0000-0000-000000000003");
    private final SecretKeySpec key=new SecretKeySpec(new byte[32],"AES");

    @Test void legitimateMaximumUnicodeRankTupleFitsBoundAndRoundTripsExactly(){
        PlaceCursorCodec codec=codec(NOW);
        String query="😀".repeat(100),region="😀".repeat(100),category="😀".repeat(100),last="😀".repeat(200);
        float score=Float.intBitsToFloat(0x3f2aaaab);
        String token=codec.encode(USER,50,query,region,category,null,new PlaceCursorCodec.Rank(4,0,score,3,last,PLACE));
        assertTrue(token.length()>1024,"old cap must be proven insufficient");
        assertTrue(token.length()<=PlaceCursorCodec.MAX_TOKEN_LENGTH);
        var decoded=codec.decode(token,USER,50,query,region,category,null);
        assertEquals(50,decoded.limit());assertEquals(4,decoded.last().matchClass());assertEquals(3,decoded.last().categoryRank());
        assertEquals(Float.floatToRawIntBits(score),Float.floatToRawIntBits(decoded.last().score()));
        assertEquals(last,decoded.last().normalizedName());assertEquals(PLACE,decoded.last().placeId());
    }

    @Test void principalFilterLimitTamperExpiryAndOversizeAreRejected(){
        PlaceCursorCodec codec=codec(NOW);
        String token=codec.encode(USER,20,"제주",null,"카페",null,new PlaceCursorCodec.Rank(1,0,0.5f,0,"제주 카페",PLACE));
        assertEquals(PLACE,codec.decode(token,USER,-1,"제주",null,"카페",null).last().placeId());
        invalid(()->codec.decode(token,OTHER,20,"제주",null,"카페",null));
        invalid(()->codec.decode(token,USER,10,"제주",null,"카페",null));
        invalid(()->codec.decode(token,USER,20,"서울",null,"카페",null));
        invalid(()->codec.decode(token,USER,20,"제주","제주","카페",null));
        invalid(()->codec.decode(token,USER,20,"제주",null,null,null));
        invalid(()->codec.decode(token,USER,20,"제주",null,"카페","35.16,129.16"));
        int middle=token.length()/2;String changed=token.substring(0,middle)+(token.charAt(middle)=='A'?"B":"A")+token.substring(middle+1);
        invalid(()->codec.decode(changed,USER,20,"제주",null,"카페",null));
        invalid(()->codec.decode("a".repeat(PlaceCursorCodec.MAX_TOKEN_LENGTH+1),USER,20,"제주",null,"카페",null));
        invalid(()->codec(NOW.plus(Duration.ofMinutes(15))).decode(token,USER,20,"제주",null,"카페",null));
        invalid(()->codec(NOW.minusSeconds(1)).decode(token,USER,20,"제주",null,"카페",null));
    }

    @Test void r3aVersionOnePrefixCursorIsRejected()throws Exception{
        ByteArrayOutputStream payload=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(payload)){
            out.writeByte(1);out.writeLong(NOW.toEpochMilli());out.writeLong(NOW.plus(Duration.ofMinutes(15)).toEpochMilli());
            uuid(out,USER);out.writeInt(20);string(out,"제주");out.writeInt(-1);out.writeInt(-1);string(out,"제주 카페");uuid(out,PLACE);
        }
        String v1=seal(payload.toByteArray(),"STOG_PLACE_CURSOR_V1".getBytes(StandardCharsets.US_ASCII));
        invalid(()->codec(NOW).decode(v1,USER,20,"제주",null,null,null));
    }

    @Test void invalidRankKindVersionAndTrailingFieldsAreRejected(){
        PlaceCursorCodec codec=codec(NOW);
        assertEquals(4,codec.decode(v3(3,"PLACE_SEARCH_R3C",4,4,0.5f,0,false,"제주"),USER,20,"제주",null,null,null).last().matchClass());
        assertEquals(5,codec.decode(v3(3,"PLACE_SEARCH_R3C",4,5,0.5f,0,false,"제주"),USER,20,"제주",null,null,null).last().matchClass());
        assertEquals(6,codec.decode(v3(3,"PLACE_SEARCH_R3C",4,6,0.5f,2,false,"제주 카페"),USER,20,"제주 카페",null,null,null).last().matchClass());
        assertEquals(9,codec.decode(v3(3,"PLACE_SEARCH_R3C",4,9,0.5f,3,false,"제주 카페"),USER,20,"제주 카페",null,null,null).last().matchClass());
        invalid(()->codec.decode(v3(2,"PLACE_SEARCH_R3C",4,1,0.5f,0,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3A",4,1,0.5f,0,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",2,1,0.5f,0,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,-1,0.5f,0,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,10,0.5f,0,false,"제주 카페"),USER,20,"제주 카페",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,6,0.5f,0,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,6,0.5f,0,false,"제주카페"),USER,20,"제주카페",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,0.5f,-1,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,0.5f,5,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,Float.NaN,0,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,Float.POSITIVE_INFINITY,0,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,1.5f,0,false,"제주"),USER,20,"제주",null,null,null));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,0.5f,0,true,"제주"),USER,20,"제주",null,null,null));
        assertEquals(2,codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,2,0.5f,0,false,"제주","35.16,129.16"),USER,20,"제주",null,null,"35.16,129.16").last().distanceBucket());
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,6,0.5f,0,false,"제주","35.16,129.16"),USER,20,"제주",null,null,"35.16,129.16"));
        invalid(()->codec.decode(v3(3,"PLACE_SEARCH_R3C",4,1,1,0.5f,0,false,"제주",null),USER,20,"제주",null,null,null));
    }

    @Test void r3cVersionTwoCursorWithoutCategoryRankIsRejected()throws Exception{
        ByteArrayOutputStream payload=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(payload)){
            out.writeByte(2);string(out,"PLACE_SEARCH_R3C");out.writeLong(NOW.toEpochMilli());out.writeLong(NOW.plus(Duration.ofMinutes(15)).toEpochMilli());
            uuid(out,USER);out.writeInt(20);string(out,"제주");out.writeInt(-1);out.writeInt(-1);
            out.writeInt(1);out.writeInt(1);out.writeInt(Float.floatToRawIntBits(0.5f));string(out,"제주 카페");uuid(out,PLACE);
        }
        byte[] v2=payload.toByteArray();
        invalid(()->codec(NOW).decode(sealUnchecked(v2,"STOG_PLACE_CURSOR_V2|PLACE_SEARCH_R3C".getBytes(StandardCharsets.US_ASCII)),USER,20,"제주",null,null,null));
        invalid(()->codec(NOW).decode(sealUnchecked(v2,PlaceCursorCodec.AAD),USER,20,"제주",null,null,null));
    }

    private String sealUnchecked(byte[] payload,byte[] aad){try{return seal(payload,aad);}catch(Exception e){throw new IllegalStateException(e);}}
    private String v3(int version,String kind,int ranking,int matchClass,float score,int categoryRank,boolean trailing,String query){
        return v3(version,kind,ranking,matchClass,0,score,categoryRank,trailing,query,null);
    }
    private String v3(int version,String kind,int ranking,int matchClass,int distanceBucket,float score,int categoryRank,boolean trailing,String query,String near){
        try{return rawV3(version,kind,ranking,matchClass,distanceBucket,score,categoryRank,trailing,query,near);}catch(Exception e){throw new IllegalStateException(e);}
    }
    private String rawV3(int version,String kind,int ranking,int matchClass,int distanceBucket,float score,int categoryRank,boolean trailing,String query,String near)throws Exception{
        ByteArrayOutputStream payload=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(payload)){
            out.writeByte(version);string(out,kind);out.writeLong(NOW.toEpochMilli());out.writeLong(NOW.plus(Duration.ofMinutes(15)).toEpochMilli());
            uuid(out,USER);out.writeInt(20);string(out,query);out.writeInt(-1);out.writeInt(-1);
            if(near==null)out.writeInt(-1);else string(out,near);
            out.writeInt(ranking);out.writeInt(matchClass);out.writeInt(distanceBucket);out.writeInt(Float.floatToRawIntBits(score));out.writeInt(categoryRank);
            string(out,"제주 카페");uuid(out,PLACE);
            if(trailing)out.writeByte(0);
        }
        return seal(payload.toByteArray(),PlaceCursorCodec.AAD);
    }
    private String seal(byte[] payload,byte[] aad)throws Exception{
        byte[] nonce=new byte[12];new SecureRandom().nextBytes(nonce);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,nonce));cipher.updateAAD(aad);
        byte[] sealed=cipher.doFinal(payload);byte[] token=new byte[nonce.length+sealed.length];
        System.arraycopy(nonce,0,token,0,nonce.length);System.arraycopy(sealed,0,token,nonce.length,sealed.length);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
    }
    private static void string(DataOutputStream out,String value)throws Exception{byte[] b=value.getBytes(StandardCharsets.UTF_8);out.writeInt(b.length);out.write(b);}
    private static void uuid(DataOutputStream out,UUID value)throws Exception{out.writeLong(value.getMostSignificantBits());out.writeLong(value.getLeastSignificantBits());}
    private PlaceCursorCodec codec(Instant now){return new PlaceCursorCodec(key,new SecureRandom(),Clock.fixed(now,ZoneOffset.UTC));}
    private static void invalid(Runnable action){PlaceCatalogException e=assertThrows(PlaceCatalogException.class,action::run);assertEquals("INVALID_CURSOR",e.code());}
}
