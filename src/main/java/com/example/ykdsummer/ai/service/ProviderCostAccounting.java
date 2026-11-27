package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.util.Locale;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Accounts each actual network attempt. Profiles bind provider host, model and billing contract. */
@Component
@ConditionalOnProperty(name={"app.ai.cost-ledger.enabled","app.ai.cost-ledger.transport-enabled"},havingValue="true")
public class ProviderCostAccounting {
    public enum Capability { CHAT, VISION, EMBEDDING, RESPONSES, IMAGE_GENERATION, IMAGE_EDIT, ASR, TTS }
    private final AiCostLedger ledger;
    private final Environment environment;
    private final ObjectMapper json;
    public ProviderCostAccounting(AiCostLedger ledger,Environment environment,ObjectMapper json){this.ledger=ledger;this.environment=environment;this.json=json;}
    public Attempt begin(Capability capability,String model,String host){
        return begin(capability,model,host,"");
    }
    public Attempt begin(Capability capability,String model,String host,String operationKey){
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||scope.userId().isBlank()||scope.journeyId().isBlank()||scope.requestId().isBlank())
            throw new IllegalStateException("Paid provider attempt requires server-owned request scope");
        if((capability==Capability.IMAGE_EDIT||capability==Capability.IMAGE_GENERATION)&&operationKey.isBlank())
            throw new IllegalStateException("Paid image attempt requires stable logical input identity");
        String prefix="app.ai.cost-ledger.profiles."+capability.name().toLowerCase(Locale.ROOT)+".";
        if((capability==Capability.IMAGE_EDIT||capability==Capability.IMAGE_GENERATION)
                &&(!model.equals(environment.getProperty(prefix+"model",""))||host==null||!host.equalsIgnoreCase(environment.getProperty(prefix+"host","")))){
            prefix="app.ai.cost-ledger.fallback-profiles."+capability.name().toLowerCase(Locale.ROOT)+".";
        }
        String expectedModel=environment.getProperty(prefix+"model","");
        String expectedHost=environment.getProperty(prefix+"host","");
        String source=environment.getProperty(prefix+"pricing-source","");
        String currency=environment.getProperty("app.ai.cost-ledger.currency","");
        BigDecimal ceiling=decimal(prefix+"attempt-ceiling",null);
        BigDecimal journeyLimit=decimal("app.ai.cost-ledger.journey-limit",null);
        if(!model.equals(expectedModel)||host==null||!host.equalsIgnoreCase(expectedHost)||source.isBlank()
                ||currency.isBlank()||ceiling==null||ceiling.signum()<=0||journeyLimit==null||journeyLimit.signum()<=0)
            throw new IllegalStateException("Provider pricing contract missing or does not match configured provider");
        String billing=environment.getProperty(prefix+"billing","UNKNOWN");
        String pricingMode=environment.getProperty("app.ai.cost-ledger.pricing-mode","VERIFIED");
        if(!pricingMode.equals("VERIFIED")&&!pricingMode.equals("SIMULATED"))
            throw new IllegalStateException("Unknown pricing mode");
        if(pricingMode.equals("SIMULATED")&&(environment.acceptsProfiles(Profiles.of("prod"))
                ||!java.util.Set.of("127.0.0.1","localhost","::1").contains(host)))
            throw new IllegalStateException("Simulated pricing is limited to local fixture providers");
        BigDecimal input=decimal(prefix+"input-price-per-million",null),output=decimal(prefix+"output-price-per-million",null);
        BigDecimal flat=decimal(prefix+"flat-price",null);
        if(billing.equals("DURATION")||billing.equals("CHARACTERS"))flat=decimal(prefix+"unit-price",null);
        long unitMillis=environment.getProperty(prefix+(billing.equals("CHARACTERS")?"billing-unit-characters":"billing-unit-ms"),Long.class,0L);
        if(!java.util.Set.of("TOKENS","FLAT_RECEIPT","DURATION","CHARACTERS").contains(billing))throw new IllegalStateException("Explicit provider billing contract required");
        if(billing.equals("TOKENS")&&(input==null||input.signum()<0||output==null||output.signum()<0))throw new IllegalStateException("Token prices required");
        if(billing.equals("FLAT_RECEIPT")&&(flat==null||flat.signum()<0||flat.compareTo(ceiling)>0))throw new IllegalStateException("Confirmed flat price required");
        if((billing.equals("DURATION")||billing.equals("CHARACTERS"))&&(flat==null||flat.signum()<0||unitMillis<=0))throw new IllegalStateException("Metered billing unit and price required");
        return new Attempt(ledger.reserve(scope.userId(),scope.journeyId(),scope.requestId(),capability.name(),model,currency,
            journeyLimit,ceiling,source,operationKey),capability,model,billing,input,output,flat,unitMillis);
    }
    public Attempt begin(Capability capability,String model,URI uri){return begin(capability,model,uri.getHost());}
    public Attempt begin(Capability capability,String model,URI uri,String operationKey){return begin(capability,model,uri.getHost(),operationKey);}
    public static String fingerprint(String value){return fingerprint(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    public static String fingerprint(byte[] bytes){try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    public static String referenceIdentity(String value){
        URI uri=URI.create(value);return "data".equalsIgnoreCase(uri.getScheme())?fingerprint(value):uri.getScheme()+"://"+uri.getAuthority()+uri.getPath();
    }
    private BigDecimal decimal(String key,BigDecimal fallback){return environment.getProperty(key,BigDecimal.class,fallback);}
    public final class Attempt implements AutoCloseable {
        private final AiCostLedger.Ticket ticket;
        private final String model,billing;
        private final Capability capability;
        private final BigDecimal inputPrice,outputPrice,flatPrice;
        private final long unitMillis;
        private boolean submitted,finished;
        private long started;
        private Attempt(AiCostLedger.Ticket ticket,Capability capability,String model,String billing,BigDecimal input,BigDecimal output,BigDecimal flat,long unitMillis){
            this.ticket=ticket;this.capability=capability;this.model=model;this.billing=billing;inputPrice=input;outputPrice=output;flatPrice=flat;this.unitMillis=unitMillis;
        }
        public void submitted(){ledger.submitted(ticket);submitted=true;started=System.nanoTime();}
        public void tokens(String returnedModel,long input,long output,String receipt){
            if(!"TOKENS".equals(billing)||!model.equals(returnedModel)||input<0||output<0||receipt==null||receipt.isBlank())return;
            settled(inputPrice.multiply(BigDecimal.valueOf(input)).add(outputPrice.multiply(BigDecimal.valueOf(output)))
                .divide(BigDecimal.valueOf(1_000_000),6,RoundingMode.CEILING),input,output,receipt);
        }
        public void flatReceipt(String receipt){
            if("FLAT_RECEIPT".equals(billing)&&receipt!=null&&!receipt.isBlank())settled(flatPrice,0,0,receipt);
        }
        public void durationReceipt(long durationMs,String receipt){
            if("DURATION".equals(billing)&&durationMs>=0&&receipt!=null&&!receipt.isBlank())
                settled(flatPrice.multiply(BigDecimal.valueOf(durationMs).divide(BigDecimal.valueOf(unitMillis),0,RoundingMode.CEILING)),0,0,receipt);
        }
        public void jsonReceipt(int status,String body){
            if(status<200||status>=300)return;
            JsonNode root;
            try {root=json.readTree(body);}catch(com.fasterxml.jackson.core.JsonProcessingException invalidReceipt){return;}
            if(root==null||!root.isObject())return;
                String receipt=root.path("id").asText(root.path("request_id").asText(""));
                if(receipt.isBlank())receipt=root.path("output").path("task_id").asText(root.path("task_id").asText(""));
                if("FLAT_RECEIPT".equals(billing)){flatReceipt(receipt);return;}
                var usage=root.path("usage");
                if("CHARACTERS".equals(billing)) {
                    var characters=usage.path("characters");
                    if(characters.isIntegralNumber()&&characters.canConvertToLong()&&characters.asLong()>=0&&!receipt.isBlank())
                        settled(flatPrice.multiply(BigDecimal.valueOf(characters.asLong()))
                            .divide(BigDecimal.valueOf(unitMillis),6,RoundingMode.CEILING),0,0,receipt);
                    return;
                }
                // Specialized cached/image token tariffs require a matching tariff implementation.
                if(usage.path("prompt_tokens_details").path("cached_tokens").asLong(0)>0
                    ||usage.path("input_tokens_details").path("cached_tokens").asLong(0)>0)return;
                // Missing values are unknown, never silently normalized to zero.
                JsonNode in=usage.has("prompt_tokens")?usage.get("prompt_tokens"):usage.get("input_tokens");
                JsonNode out=usage.has("completion_tokens")?usage.get("completion_tokens"):usage.get("output_tokens");
                if(in!=null&&in.isIntegralNumber()&&((out==null&&capability==Capability.EMBEDDING)||(out!=null&&out.isIntegralNumber())))
                    tokens(root.path("model").asText(""),in.asLong(),out==null?0:out.asLong(),receipt);
        }
        private void settled(BigDecimal cost,long input,long output,String receipt){
            if(!submitted||finished)throw new IllegalStateException("Provider receipt outside active attempt");
            finished=ledger.reported(ticket,cost,input,output,elapsed(),receipt);
        }
        private long elapsed(){return submitted?(System.nanoTime()-started)/1_000_000:0;}
        @Override public void close(){if(finished)return;if(submitted)ledger.unknown(ticket,elapsed());else ledger.notSubmitted(ticket);finished=true;}
    }
}
