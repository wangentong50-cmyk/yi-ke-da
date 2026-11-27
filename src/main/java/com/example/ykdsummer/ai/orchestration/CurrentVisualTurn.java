package com.example.ykdsummer.ai.orchestration;

import java.util.List;

/** Transport facts for the current request, separate from conversational memory. */
public final class CurrentVisualTurn {
    private static final ThreadLocal<State> CURRENT = new ThreadLocal<>();

    private CurrentVisualTurn() { }

    public static Scope open(boolean userUpload, boolean verifiedExternalQuote,
                             List<Garment> garments) {
        return open(userUpload, verifiedExternalQuote, garments, List.of());
    }

    public static Scope open(boolean userUpload, boolean verifiedExternalQuote,
                             List<Garment> garments, List<Image> uploadedImages) {
        State previous = CURRENT.get();
        CURRENT.set(new State(userUpload, verifiedExternalQuote, garments, uploadedImages));
        return () -> {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        };
    }

    public static State current() {
        State value = CURRENT.get();
        return value == null ? new State(false, false, List.of(), List.of()) : value;
    }

    public record Garment(String referenceId, String assetId, int version,
                          String category, String description) { }

    public record Image(String assetId, int version) { }

    public record State(boolean userUpload, boolean verifiedExternalQuote, List<Garment> garments,
                        List<Image> uploadedImages) {
        public State(boolean userUpload, boolean verifiedExternalQuote, List<Garment> garments) {
            this(userUpload, verifiedExternalQuote, garments, List.of());
        }

        public State {
            garments = garments == null ? List.of() : List.copyOf(garments);
            uploadedImages = uploadedImages == null ? List.of() : List.copyOf(uploadedImages);
        }
    }

    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
