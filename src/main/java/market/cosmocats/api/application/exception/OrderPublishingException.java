package market.cosmocats.api.application.exception;

public class OrderPublishingException extends RuntimeException {
    public OrderPublishingException(String message, Throwable cause) {
        super(message, cause);
    }
}
