package com.example.ykdsummer.fashion.web;

import com.example.ykdsummer.fashion.application.FashionColorReviewService;
import com.example.ykdsummer.fashion.domain.FashionColorTaxonomy;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Controller
@RequestMapping("/admin/color-review")
@ConditionalOnProperty(name={"app.admin.enabled","app.persistence.enabled"},havingValue="true")
public class FashionColorReviewController {
    private final FashionColorReviewService service;
    public FashionColorReviewController(FashionColorReviewService service){this.service=service;}
    @GetMapping public String page(){return "admin/color-review";}
    @GetMapping("/queue") @ResponseBody public Object queue(@RequestParam(defaultValue="0")long after){return service.queue(after);}
    @GetMapping("/colors") @ResponseBody public Object colors(){return FashionColorTaxonomy.shades();}
    @GetMapping("/{id}") @ResponseBody public Object detail(@PathVariable long id){return service.detail(id);}
    @GetMapping("/{id}/image") public ResponseEntity<byte[]> image(@PathVariable long id){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM).body(service.original(id));}
    @PostMapping("/{id}/preview") @ResponseBody public Object preview(@PathVariable long id,@RequestBody FashionColorReviewService.Review review){return service.preview(id,review);}
    @PostMapping("/{id}/publish") @ResponseBody public Object publish(@PathVariable long id,@RequestBody FashionColorReviewService.Review review,java.security.Principal principal){return service.publish(id,review,principal.getName());}
    @ExceptionHandler(IllegalArgumentException.class) @ResponseBody public ResponseEntity<?> invalid(IllegalArgumentException e){return ResponseEntity.status(409).body(java.util.Map.of("message",e.getMessage()));}
}
