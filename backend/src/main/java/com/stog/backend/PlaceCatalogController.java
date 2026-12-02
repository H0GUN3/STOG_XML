package com.stog.backend;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/places")
final class PlaceCatalogController {
    private final PlaceCatalogService service;
    private final PlaceWebImageService webImages;
    private final PlaceTourDetailService tourDetails;
    PlaceCatalogController(PlaceCatalogService service,PlaceWebImageService webImages,PlaceTourDetailService tourDetails) { this.service=service; this.webImages=webImages; this.tourDetails=tourDetails; }

    @GetMapping
    ResponseEntity<SearchResponse> search(Authentication authentication,HttpServletRequest request) {
        UUID principal=principal(authentication);
        Map<String,String[]> parameters=requireQueries(request,Set.of("query","region","category","near","limit","cursor"));
        String query=searchKey(required(parameters,"query"),2,100);
        String region=optionalNormalized(parameters,"region");
        String category=optionalNormalized(parameters,"category");
        String cursor=optional(parameters,"cursor");
        if (cursor!=null && cursor.isEmpty()) throw invalidCursor();
        int limit=parseLimit(optional(parameters,"limit"),cursor!=null);
        PlaceCatalogService.Page page=service.search(principal,query,region,category,near(optional(parameters,"near")),limit,cursor);
        return privateJson(new SearchResponse(page.items().stream().map(this::summary).toList(),page.nextCursor()));
    }

    @GetMapping("/{placeId}")
    ResponseEntity<DetailResponse> detail(@PathVariable String placeId,Authentication authentication,HttpServletRequest request) {
        principal(authentication); requireQueries(request,Set.of());
        PlaceCatalogService.Place place=service.detail(TripProductController.canonicalUuid(placeId));
        String imageUrl=place.imageUrl();
        PlaceWebImageService.Hit web=imageUrl==null?webImages.find(place.placeId(),place.name(),place.regionLabel()):null;
        if(web!=null) imageUrl="/api/places/"+place.placeId()+"/web-photo";
        return privateJson(new DetailResponse(place.placeId(),place.name(),place.category(),place.regionLabel(),place.address(),
            place.roadAddress(),place.description(),place.latitude(),place.longitude(),imageUrl,
            web==null?null:web.source(),web==null?null:web.link(),tourDetails.find(place.placeId())));
    }

    /** A web search picture relayed for a place without its own; kept in memory only (see PlaceWebImageService). */
    @GetMapping("/{placeId}/web-photo")
    ResponseEntity<byte[]> webPhoto(@PathVariable String placeId,Authentication authentication,HttpServletRequest request) {
        principal(authentication); requireQueries(request,Set.of());
        PlaceCatalogService.Place place=service.detail(TripProductController.canonicalUuid(placeId));
        return picture(webImages.photo(place.placeId(),place.name(),place.regionLabel()));
    }

    @GetMapping("/{placeId}/web-thumb")
    ResponseEntity<byte[]> webThumb(@PathVariable String placeId,Authentication authentication,HttpServletRequest request) {
        principal(authentication); requireQueries(request,Set.of());
        PlaceCatalogService.Place place=service.detail(TripProductController.canonicalUuid(placeId));
        return picture(webImages.thumbnail(place.placeId(),place.name(),place.regionLabel()));
    }

    /** LINK-IMPORT-003: the Instagram thumbnail kept for a user-added place. */
    @GetMapping("/{placeId}/photo")
    ResponseEntity<byte[]> photo(@PathVariable String placeId,Authentication authentication,HttpServletRequest request) {
        principal(authentication); requireQueries(request,Set.of());
        return ProfileController.jpeg(service.photo(TripProductController.canonicalUuid(placeId)));
    }

    static String searchKey(String raw,int minimum,int maximum) {
        String value=displayText(raw,minimum,maximum).toLowerCase(Locale.ROOT);
        StringBuilder collapsed=new StringBuilder(value.length()); boolean whitespace=false;
        for (int offset=0;offset<value.length();) {
            int cp=value.codePointAt(offset); offset+=Character.charCount(cp);
            if (unicodeWhitespace(cp)) whitespace=true;
            else { if (whitespace && collapsed.length()>0) collapsed.append(' '); collapsed.appendCodePoint(cp); whitespace=false; }
        }
        return collapsed.toString();
    }
    private static String optionalNormalized(Map<String,String[]> parameters,String key) {
        String value=optional(parameters,key); return value==null?null:searchKey(value,1,100);
    }
    private static String displayText(String raw,int minimum,int maximum) {
        if(raw==null) throw invalid(); String value=Normalizer.normalize(raw,Normalizer.Form.NFC);
        int start=0,end=value.length();
        while(start<end&&unicodeWhitespace(value.codePointAt(start))) start+=Character.charCount(value.codePointAt(start));
        while(end>start&&unicodeWhitespace(value.codePointBefore(end))) end-=Character.charCount(value.codePointBefore(end));
        value=value.substring(start,end); long count=value.codePoints().count();
        if(count<minimum||count>maximum||value.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        return value;
    }
    private static boolean unicodeWhitespace(int cp){return Character.isWhitespace(cp)||Character.isSpaceChar(cp);}
    private static Map<String,String[]> requireQueries(HttpServletRequest request,Set<String> allowed){
        Map<String,String[]> map=request.getParameterMap();
        for(var entry:map.entrySet()) if(!allowed.contains(entry.getKey())||entry.getValue().length!=1) throw invalid();
        return map;
    }
    private static String required(Map<String,String[]> map,String key){String value=optional(map,key);if(value==null)throw invalid();return value;}
    private static String optional(Map<String,String[]> map,String key){String[] values=map.get(key);return values==null?null:values[0];}
    /** "lat,lng" from the app, rounded to two decimals (about 1 km) before it reaches ranking or a cursor. */
    private static PlaceCatalogService.Near near(String value){
        if(value==null) return null;
        if(!value.matches("-?[0-9]{1,3}(\\.[0-9]{1,6})?,-?[0-9]{1,3}(\\.[0-9]{1,6})?")) throw invalid();
        String[] parts=value.split(",");
        double latitude=Math.round(Double.parseDouble(parts[0])*100)/100.0,longitude=Math.round(Double.parseDouble(parts[1])*100)/100.0;
        if(latitude<-90||latitude>90||longitude<-180||longitude>180) throw invalid();
        return new PlaceCatalogService.Near(latitude,longitude);
    }
    private static int parseLimit(String value,boolean cursor){
        if(value==null)return cursor?-1:20;if(!value.matches("[0-9]+")||value.length()>2)throw invalid();
        try{int parsed=Integer.parseInt(value);if(parsed<1||parsed>50)throw invalid();return parsed;}catch(NumberFormatException e){throw invalid();}
    }
    private static UUID principal(Authentication auth){
        if(auth==null||!(auth.getPrincipal() instanceof AuthenticatedUser user))throw new PlaceCatalogException(401,"AUTHENTICATION_REQUIRED","Authentication is required");
        return user.userId();
    }
    private SummaryResponse summary(PlaceCatalogService.Place p){return new SummaryResponse(p.placeId(),p.name(),p.category(),p.regionLabel(),p.address(),p.latitude(),p.longitude(),webImages.listImageUrl(p.placeId(),p.imageUrl()),p.distanceMeters());}
    private static ResponseEntity<byte[]> picture(byte[] bytes){
        if(!PlaceWebImageService.webp(bytes)) return ProfileController.jpeg(bytes);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("image/webp")).header("Cache-Control","private, no-store")
            .header("X-Content-Type-Options","nosniff").contentLength(bytes.length).body(bytes);
    }
    private static <T> ResponseEntity<T> privateJson(T body){return ResponseEntity.ok().header("Cache-Control","private, no-store").header("X-Content-Type-Options","nosniff").body(body);}
    private static PlaceCatalogException invalid(){return new PlaceCatalogException(400,"INVALID_REQUEST","The request is invalid");}
    private static PlaceCatalogException invalidCursor(){return new PlaceCatalogException(400,"INVALID_CURSOR","The cursor is invalid");}

    record SearchResponse(List<SummaryResponse> items,@JsonProperty("next_cursor") String nextCursor){}
    record SummaryResponse(@JsonProperty("place_id") UUID placeId,String name,String category,
        @JsonProperty("region_label") String regionLabel,String address,BigDecimal latitude,BigDecimal longitude,
        @JsonProperty("image_url") String imageUrl,@JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("distance_m") Integer distanceMeters){}
    record DetailResponse(@JsonProperty("place_id") UUID placeId,String name,String category,
        @JsonProperty("region_label") String regionLabel,String address,@JsonProperty("road_address") String roadAddress,
        String description,BigDecimal latitude,BigDecimal longitude,@JsonProperty("image_url") String imageUrl,
        @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("image_source") String imageSource,
        @JsonInclude(JsonInclude.Include.NON_NULL) @JsonProperty("image_link") String imageLink,
        @JsonInclude(JsonInclude.Include.NON_NULL) PlaceTourDetailService.Info info){}
}
