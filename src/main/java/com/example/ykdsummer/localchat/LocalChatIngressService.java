package com.example.ykdsummer.localchat;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.bot.service.ILinkReplyService;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;

/** Serializes turns per local browser session and forwards them through the shared channel ingress. */
@Service
public class LocalChatIngressService {
    private final ILinkReplyService replies;
    private final Cache<String, ReentrantLock> locks = Caffeine.newBuilder()
            .maximumSize(2_000).expireAfterAccess(Duration.ofHours(2)).build();

    public LocalChatIngressService(ILinkReplyService replies) {
        this.replies = replies;
    }

    public ILinkReply submit(String userId, String prompt, List<AiImage> images) {
        return submit(userId, prompt, images, null);
    }

    public ILinkReply submit(String userId, String prompt, List<AiImage> images, String requestId) {
        ReentrantLock lock = locks.get(userId, ignored -> new ReentrantLock());
        lock.lock();
        try {
            return replies.createLocalReply(userId, prompt, images, requestId);
        } finally {
            lock.unlock();
        }
    }
    public ILinkReply submitQuoted(String user,String prompt,com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage image,String requestId){
        ReentrantLock lock=locks.get(user,ignored->new ReentrantLock());lock.lock();
        try{return replies.createLocalQuotedReply(user,prompt,image,requestId);}finally{lock.unlock();}
    }
    public ILinkReply submitQuoted(String user,String prompt,List<com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage> images,String requestId){
        ReentrantLock lock=locks.get(user,ignored->new ReentrantLock());lock.lock();
        try{return replies.createLocalQuotedReply(user,prompt,images,requestId);}finally{lock.unlock();}
    }

    /** Serializes explicit conversation resets with messages from the same browser session. */
    public void startNewConversation(String userId) {
        ReentrantLock lock = locks.get(userId, ignored -> new ReentrantLock());
        lock.lock();
        try {
            replies.clearLocalConversation(userId);
        } finally {
            lock.unlock();
        }
    }
}
