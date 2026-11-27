package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Public candidate images only; bounded work, preserved source order and no failed-image placeholders. */
public final class BoundedCandidateImageReads {
    private static final ThreadPoolExecutor READERS=new ThreadPoolExecutor(4,4,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(24),r->{var t=new Thread(r,"fashion-candidate-image");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    static{READERS.allowCoreThreadTimeOut(true);}
    public record Result(List<FashionExternalCandidate> candidates,Map<String,byte[]> bytes,int attempted,boolean budgetLimited){public Result{candidates=List.copyOf(candidates);bytes=Map.copyOf(bytes);}}
    public static Result read(List<FashionExternalCandidate> pool,Function<FashionExternalCandidate,Optional<byte[]>> reader,int limit,long budgetMs,BiConsumer<List<FashionExternalCandidate>,Map<String,byte[]>> firstBatch){
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(Math.max(1,budgetMs));var selected=new ArrayList<FashionExternalCandidate>();var data=new LinkedHashMap<String,byte[]>();int attempted=0;boolean preview=false,limited=false;
        var unique=pool.stream().filter(c->c!=null&&!c.imageAssetId().isBlank()&&c.imageAssetVersion()>0).collect(java.util.stream.Collectors.toMap(FashionExternalCandidate::candidateCode,c->c,(a,b)->a,LinkedHashMap::new)).values().stream().limit(Math.min(20,Math.max(0,limit))).toList();
        for(int offset=0;offset<unique.size();offset+=4){
            var batch=unique.subList(offset,Math.min(unique.size(),offset+4));var futures=new ArrayList<Future<Optional<byte[]>>>();
            for(var c:batch){try{futures.add(READERS.submit(()->reader.apply(c)));attempted++;}catch(RejectedExecutionException full){futures.add(null);limited=true;}}
            try{for(int i=0;i<futures.size();i++){var f=futures.get(i);if(f==null)continue;long left=deadline-System.nanoTime();if(left<=0){limited=true;break;}
                try{var bytes=f.get(Math.min(left,TimeUnit.MILLISECONDS.toNanos(2500)),TimeUnit.NANOSECONDS).orElse(null);var c=batch.get(i);if(bytes==null||bytes.length==0||bytes.length>8_000_000)continue;
                    if(c.imageSha256().matches("[0-9a-fA-F]{64}")&&!c.imageSha256().equalsIgnoreCase(com.example.ykdsummer.ai.service.LocalImageAssetStore.sha256(bytes)))continue;
                    selected.add(c);data.put(c.candidateCode(),bytes);
                }catch(InterruptedException stopped){Thread.currentThread().interrupt();limited=true;break;}catch(TimeoutException timeout){limited=true;f.cancel(true);}catch(ExecutionException failure){/* unavailable image is not a candidate */}
            }}finally{futures.stream().filter(Objects::nonNull).filter(f->!f.isDone()).forEach(f->f.cancel(true));}
            if(!preview&&selected.size()>=Math.min(6,unique.size())){preview=true;firstBatch.accept(List.copyOf(selected.subList(0,Math.min(6,selected.size()))),Map.copyOf(data));}
            if(System.nanoTime()>=deadline||Thread.currentThread().isInterrupted()){limited=true;break;}
        }
        if(!preview&&!selected.isEmpty())firstBatch.accept(List.copyOf(selected.subList(0,Math.min(6,selected.size()))),Map.copyOf(data));
        return new Result(selected,data,attempted,limited);
    }
}
