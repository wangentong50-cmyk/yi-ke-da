package com.example.ykdsummer.fashion.web;
import com.example.ykdsummer.fashion.application.ColorPaletteService;
import org.springframework.web.bind.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
@RestController
@RequestMapping("/admin/color-palette")
@ConditionalOnProperty(name={"app.admin.enabled","app.persistence.enabled"},havingValue="true")
public class ColorPaletteAdminController {
    private final ColorPaletteService palettes;
    public ColorPaletteAdminController(ColorPaletteService palettes){this.palettes=palettes;}
    @GetMapping("/ui") public org.springframework.web.servlet.ModelAndView ui(){return new org.springframework.web.servlet.ModelAndView("admin/color-palette");}
    @GetMapping public Object current(){return palettes.current();}
    @GetMapping("/proposals") public Object proposals(){return palettes.proposals();}
    @PostMapping("/publish") public Object publish(@RequestBody ColorPaletteService.Publication value,java.security.Principal principal){return palettes.publish(value,principal.getName());}
    @ExceptionHandler(IllegalArgumentException.class) @ResponseStatus(org.springframework.http.HttpStatus.CONFLICT)
    public Object invalid(IllegalArgumentException e){return java.util.Map.of("message",e.getMessage());}
}
