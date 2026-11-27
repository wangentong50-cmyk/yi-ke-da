package com.example.ykdsummer.fashion.domain;

import java.util.*;
import java.util.regex.*;

/** Shared lexical evidence. An unresolved phrase is never reduced to its base-color substring. */
public final class ColorIntentResolver {
    private ColorIntentResolver() { }
    // Recognized sentence/garment boundaries, never a whitelist of unknown color modifiers.
    // Text left between the last boundary and a known color may qualify that color:
    // e.g. 靛 + 蓝, 钴 + 蓝, 葡萄 + 紫. Preserve it for semantic clarification.
    private static final Pattern COLOR_CONTEXT_BOUNDARY = Pattern.compile(
        "帮我|给我|为我|我想要|我想|想要|想|我要|要|需要|不需要|不想要|不喜欢|不要|不推荐|少推荐|推荐|减少|排除|取消|撤销|恢复|选择|挑选|挑|找|搜索|购买|买|换|搭配|搭|配|保留|穿|看看|看|必须|只能|只要|一定要|以后|今后|长期|记住|本次对话|本次旅程|这次|本次|今天|暂时|再|仍然|还是|就是|是|一件|一个|一条|一些|几件|几条|一点|件|个|条|的|和|及|或|与|而且|以及|上衣|上装|下装|衬衫|裤子|长裤|短裤|工装裤|连衣裙|裙子|外套|夹克|卫衣|毛衣|针织衫|衣服|衣物|服装|T恤|短袖|长袖|短款|长款|中长款|连帽|宽松|修身|合身|直筒|薄款|厚款|纯棉|棉质|棉麻|亚麻|真丝|羊毛|通勤|休闲|正式|商务|运动|简约|纯色|条纹|格纹|印花|[\\s、,，。；;：:！!？?]");

    private static String colorQualifier(String text, int boundary, int colorStart) {
        String prefix = text.substring(boundary, colorStart);
        int end = 0;
        var matcher = COLOR_CONTEXT_BOUNDARY.matcher(prefix);
        while (matcher.find()) end = matcher.end();
        String remainder = prefix.substring(end);
        return remainder.matches("[\\p{IsHan}]+") ? remainder : "";
    }
    public record Mention(String phrase,int start,int end,String code,String operation,String strength,
            String requirement,String lifetime,String category,String coverage,boolean relatedPenalty,boolean reference) { }
    public record Result(List<Mention> mentions,List<String> unresolved,String question,boolean longTerm) {
        public boolean needsClarification(){return !question.isBlank();}
        public String facts(){return "已核实颜色线索（保留否定、品类与范围；不得自行降成基础色）："+mentions+
            (unresolved.isEmpty()?"":"；未确定表达："+unresolved)+"。长期写入仍须核验完整原话与授权。";}
    }
    /** A family anchor is evidence about the complete unresolved term, never a substitute shade. */
    public static String unresolvedFamily(String raw) {
        var unresolved=resolve(raw).unresolved();
        if(unresolved.size()!=1)return "";
        String term=unresolved.getFirst();
        record Span(int start,int end,String family){}
        var spans=new ArrayList<Span>();
        FashionColorTaxonomy.aliases().forEach((alias,code)->{
            if(alias.matches("[\\p{IsHan}]+")){
                var matcher=Pattern.compile(Pattern.quote(alias)).matcher(term);
                while(matcher.find())spans.add(new Span(matcher.start(),matcher.end(),FashionColorTaxonomy.family(code)));
            }
        });
        spans.sort(Comparator.<Span>comparingInt(s->s.end()-s.start()).reversed());
        var chosen=new ArrayList<Span>();
        for(var span:spans)if(chosen.stream().noneMatch(s->span.start()<s.end()&&span.end()>s.start()))chosen.add(span);
        var families=chosen.stream().map(Span::family).filter(f->!f.isBlank()).distinct().toList();
        return families.size()==1?families.getFirst():"";
    }
    public static Result resolve(String input) {
        String text=input==null?"":input;
        record Hit(String phrase,int start,int end,String code) { }
        var hits=new ArrayList<Hit>();
        for(var e:FashionColorTaxonomy.aliases().entrySet()) {
            if(e.getKey().isBlank())continue;
            var matcher=Pattern.compile(Pattern.quote(e.getKey()),Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE).matcher(text);
            while(matcher.find()) {
                if(e.getKey().matches("[A-Z_]+") && (matcher.start()>0&&String.valueOf(text.charAt(matcher.start()-1)).matches("[A-Za-z0-9_]")
                    ||matcher.end()<text.length()&&String.valueOf(text.charAt(matcher.end())).matches("[A-Za-z0-9_]")))continue;
                hits.add(new Hit(matcher.group(),matcher.start(),matcher.end(),e.getValue()));
            }
        }
        hits.sort(Comparator.<Hit>comparingInt(h->h.end()-h.start()).reversed().thenComparingInt(Hit::start));
        var chosen=new ArrayList<Hit>();
        for(var h:hits)if(chosen.stream().noneMatch(c->h.start()<c.end()&&h.end()>c.start()))chosen.add(h);
        chosen.sort(Comparator.comparingInt(Hit::start));
        var mentions=new ArrayList<Mention>();var unresolved=new ArrayList<String>();String question="";
        boolean longTerm=text.matches("(?s).*(以后|今后|长期|一直|记住).*" )&&!text.matches("(?s).*(不是以后|不要记住|不用记住|别记住|朋友说|别人说|举个例子|假如).*" );
        for(var h:chosen) {
            int boundary=0;for(int i=h.start()-1;i>=0;i--)if("，,。；;！!？?\n".indexOf(text.charAt(i))>=0){boundary=i+1;break;}
            String prefix=text.substring(boundary,h.start()), suffix=text.substring(h.end(),Math.min(text.length(),h.end()+12));
            var modifier=Pattern.compile("(一点点|带点|偏|浅|淡|深|暗|亮|艳|灰|复古|莫兰迪|草莓|树莓|车厘子|豆沙|砖|枣|铁锈|雾霾|海军|孔雀|蒂芙尼|燕麦|奶茶|焦糖|鹅|鸭蛋|宝石|勃艮第)$").matcher(prefix);
            boolean relative=prefix.matches("(?s).*比.*(这件|那件|当前).*" );
            boolean accent=prefix.matches("(?s).*(一点点|带点|少量)$")||suffix.matches("(?s).*(点缀|袖口|领口|面积).*" );
            boolean compound = chosen.stream().anyMatch(previous -> previous.end() == h.start());
            String qualifier = compound ? "" : colorQualifier(text, boundary, h.start());
            if((!compound&&modifier.find())||accent||relative||!qualifier.isBlank()) {
                String phrase=(!qualifier.isBlank()?qualifier:modifier.find(0)?modifier.group():"")+h.phrase();unresolved.add(phrase);
                if(question.isBlank())question=accent?"你是想要整体浅一点的颜色，还是只有少量颜色点缀？请说明具体颜色或提供参考图。":
                    "“"+phrase+"”还不能唯一对应已确认的颜色，请选择具体色名或提供参考图；原来的品类和排除要求会保留。";
                continue;
            }
            if(prefix.matches("(?s).*(不是不要|并非不要|朋友说|别人说|假如|比如说|举例).*")) {
                unresolved.add(text.substring(boundary,h.end()));if(question.isBlank())question="请确认这是你本次实际的颜色要求，还是引用或举例？";continue;
            }
            // Include list coordinators so '不要蓝色、酒红色' preserves the same operation.
            String localPrefix=prefix;
            for(var previous:chosen)if(previous.end()<=h.start()&&previous.start()>=boundary)localPrefix=localPrefix.replace(previous.phrase(),"");
            localPrefix=localPrefix.replaceAll("[、和及或与\\s]","");
            boolean negative=localPrefix.matches("(?s).*(不要|不想要|不需要|不喜欢|排除|不推荐|别)(再|给我|为我|推荐|穿|选|的|衣服)*$");
            boolean soft=localPrefix.matches("(?s).*(少推荐|少给|减少)(再|给我|推荐)*$")||suffix.matches("^(色|的|衣服|衬衫|裤子|外套|上衣|一点|一些|\\s)*(少推荐|少给|少一些|减少).*" );
            negative=negative||soft;
            boolean remove=prefix.matches("(?s).*(取消|撤销|不再排除|恢复推荐).*" );
            String category="ALL";
            var categories=new LinkedHashMap<String,String>();categories.put("衬衫","SHIRT");categories.put("上衣","TOP");categories.put("牛仔裤","JEANS");categories.put("短裤","SHORTS");categories.put("裤子","PANTS");categories.put("下装","BOTTOM");categories.put("外套","OUTERWEAR");categories.put("裙子","SKIRT");categories.put("连衣裙","DRESS");categories.put("T恤","T_SHIRT");categories.put("卫衣","HOODIE");categories.put("毛衣","SWEATER");
            String segment=text.substring(boundary,Math.min(text.length(),h.end()+12));
            int nextColor=chosen.stream().filter(other->other.start()>=h.end()).mapToInt(Hit::start).min().orElse(text.length());
            String categorySegment=text.substring(boundary,Math.min(text.length(),nextColor));int bestDistance=Integer.MAX_VALUE;
            for(var c:categories.entrySet()) {int position=categorySegment.indexOf(c.getKey());
                while(position>=0){int absolute=boundary+position;int distance=absolute>=h.end()?absolute-h.end():h.start()-absolute;
                    if(distance>=0&&distance<bestDistance){bestDistance=distance;category=c.getValue();}position=categorySegment.indexOf(c.getKey(),position+1);}
            }
            int futureIndex=-1;var future=Pattern.compile("以后|今后|长期|一直|记住").matcher(text);if(future.find())futureIndex=future.start();
            boolean durable=longTerm&&(futureIndex<h.start()||segment.matches("(?s).*(以后|今后|长期|一直|记住).*"))&&!segment.matches("(?s).*(这次|本次|今天|暂时).*" );
            mentions.add(new Mention(h.phrase(),h.start(),h.end(),h.code(),remove?"REMOVE":negative?"EXCLUDE":"INCLUDE",soft?"SOFT":"HARD",
                text.matches("(?s).*(必须|只能|只要|一定要|其他颜色不要|不要替代).*" )?"REQUIRED":"PREFERRED",
                durable?"LONG_TERM":segment.contains("本次对话")||text.contains("本次旅程")?"JOURNEY":"TARGET",category,
                negative?"SIGNIFICANT_COLORS":"PRIMARY",!text.matches("(?s).*(其他.*正常推荐|其他.*都可以|不要.*降权).*"),
                prefix.matches("(?s).*(之前|早先|历史|选过|保留|这件|那件).*" )&&text.substring(h.end()).matches("(?s).*(搭|配|换).*")));
        }
        var unknown=Pattern.compile("[\\p{IsHan}]{1,8}色").matcher(text);
        while(unknown.find())if(chosen.stream().noneMatch(h->unknown.start()<h.end()&&unknown.end()>h.start())
                &&!unknown.group().endsWith("颜色")&&!unknown.group().matches(".*(深色|浅色|纯色|亮色|配色|变色)$")) {
            String phrase=unknown.group().replaceFirst("^(以后|请|帮我|我想要|我要|推荐|不要|找|要)+","");
            unresolved.add(phrase);if(question.isBlank())question="“"+phrase+"”还没有经过确认的颜色解释，请提供具体色名或参考图。";
        }
        var positiveColors=mentions.stream().filter(m->m.operation().equals("INCLUDE")&&!m.reference()).toList();
        boolean separateGarments=positiveColors.size()>1&&positiveColors.stream().noneMatch(m->m.category().equals("ALL"))
            &&positiveColors.stream().map(Mention::category).distinct().count()==positiveColors.size();
        if(!longTerm&&positiveColors.size()>1&&!separateGarments) {
            String span=text.substring(positiveColors.getFirst().start(),positiveColors.getLast().end());
            if(span.contains("或")||text.contains("各一")) {unresolved.add(span);question="你想选择其中一种颜色，还是要一件同时带有这些颜色的衣服？请先确认一种具体颜色。";}
            else mentions=new ArrayList<>(mentions.stream().map(m->m.operation().equals("INCLUDE")&&!m.reference()?new Mention(m.phrase(),m.start(),m.end(),m.code(),m.operation(),m.strength(),"REQUIRED",m.lifetime(),m.category(),"SIGNIFICANT_COLORS",m.relatedPenalty(),false):m).toList());
        }
        return new Result(List.copyOf(mentions),List.copyOf(unresolved),question,longTerm);
    }
    public static List<ColorConstraint> normalize(String raw,List<ColorConstraint> proposed) {
        var result=resolve(raw);validate(raw,proposed);
        return proposed.stream().map(c->{var m=result.mentions().stream().filter(v->v.code().equals(c.value())&&v.operation().equals(c.operation().name())).findFirst();
            return m.isEmpty()?c:new ColorConstraint(c.category(),c.value(),c.operation(),c.strength(),c.matchScope(),ColorConstraint.Coverage.valueOf(m.get().coverage()),c.lifetime(),c.evidence(),
                c.operation()==ColorConstraint.Operation.INCLUDE?ColorConstraint.Requirement.valueOf(m.get().requirement()):ColorConstraint.Requirement.REQUIRED,m.get().relatedPenalty(),c.interpretedAlternatives(),c.interpretationFamily());}).toList();
    }
    /** Validate a model's chosen colors against deterministic, resolved evidence. */
    public static void validate(String raw,List<ColorConstraint> constraints) {
        var result=resolve(raw);if(result.needsClarification())throw new IllegalArgumentException(result.question());
        for(var m:result.mentions()) {
            if(m.lifetime().equals("LONG_TERM")||m.reference())continue;
            if(constraints.stream().noneMatch(c->c.value().equals(m.code())&&c.operation().name().equals(m.operation())
                    &&c.strength().name().equals(m.strength())))throw new IllegalArgumentException("颜色计划遗漏或改变了原话的颜色、否定或强度");
        }
    }
}
