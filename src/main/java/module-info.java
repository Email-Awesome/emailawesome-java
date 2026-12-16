/** Official Java client for the Email Awesome email validation API. */
module com.emailawesome.sdk {
  requires java.net.http;
  requires com.fasterxml.jackson.databind;

  exports com.emailawesome.sdk;
  exports com.emailawesome.sdk.model;
  exports com.emailawesome.sdk.errors;
}
