package eu.wohlben.qits.agents.service.control;

/**
 * A refusal the domain states and the REST layer turns into a status: {@link Kind#BAD_REQUEST} is
 * 400, {@link Kind#FORBIDDEN} 403, {@link Kind#NOT_FOUND} 404, {@link Kind#CONFLICT} 409, {@link
 * Kind#TOO_LARGE} 413 and {@link Kind#UNAVAILABLE} 503. The message is the answer's text, so it
 * never carries a token. A refusal with a machine code (qits-3212's migration refusals) starts its
 * text with it: {@code CODE: why} ({@link #conflict(String, String)}).
 */
public class AgentsException extends RuntimeException {

  /** Which status the refusal is. */
  public enum Kind {
    BAD_REQUEST,
    FORBIDDEN,
    NOT_FOUND,
    CONFLICT,
    /** A body over its cap (413). */
    TOO_LARGE,
    /** A peer this answer depends on could not be asked (503). */
    UNAVAILABLE
  }

  private final Kind kind;

  public AgentsException(Kind kind, String message) {
    super(message);
    this.kind = kind;
  }

  public Kind kind() {
    return kind;
  }

  public static AgentsException badRequest(String message) {
    return new AgentsException(Kind.BAD_REQUEST, message);
  }

  public static AgentsException forbidden(String message) {
    return new AgentsException(Kind.FORBIDDEN, message);
  }

  public static AgentsException notFound(String message) {
    return new AgentsException(Kind.NOT_FOUND, message);
  }

  public static AgentsException conflict(String message) {
    return new AgentsException(Kind.CONFLICT, message);
  }

  /** A 409 whose text is {@code <code>: <message>}, the code first so a client can branch on it. */
  public static AgentsException conflict(String code, String message) {
    return new AgentsException(Kind.CONFLICT, code + ": " + message);
  }

  public static AgentsException tooLarge(String message) {
    return new AgentsException(Kind.TOO_LARGE, message);
  }

  public static AgentsException unavailable(String message) {
    return new AgentsException(Kind.UNAVAILABLE, message);
  }
}
