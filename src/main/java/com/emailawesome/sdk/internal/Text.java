package com.emailawesome.sdk.internal;

/** Internal text helpers. Not part of the public API. */
public final class Text {
  private Text() {}

  /**
   * True when the value is null or every code point is Unicode White_Space. {@code trim}, {@code
   * isBlank} and {@code Character.isWhitespace} each match a different set, so none is used.
   *
   * @param value the text, may be null
   * @return whether it is blank
   */
  public static boolean isBlank(String value) {
    return value == null || value.codePoints().allMatch(Text::isWhiteSpace);
  }

  private static boolean isWhiteSpace(int cp) {
    return (cp >= 0x0009 && cp <= 0x000D)
        || cp == 0x0020
        || cp == 0x0085
        || cp == 0x00A0
        || cp == 0x1680
        || (cp >= 0x2000 && cp <= 0x200A)
        || cp == 0x2028
        || cp == 0x2029
        || cp == 0x202F
        || cp == 0x205F
        || cp == 0x3000;
  }
}
