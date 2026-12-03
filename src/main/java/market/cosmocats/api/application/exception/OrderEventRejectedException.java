package market.cosmocats.api.application.exception;

/**
 * An order-placed event that can never be stored (unknown products, malformed data).
 * Retrying will not help, so the consumer sends it straight to the dead-letter topic.
 */
public class OrderEventRejectedException extends RuntimeException {
    public OrderEventRejectedException(String message) {
        super(message);
    }
}
