package com.agentos.orchestration.application;

/** An advisory completion marker. Tool input is selected by the existing approval flow. */
final class TextToolProposal {
  static final String MARKER = "AGENTOS_TOOL_PROPOSAL:text.metrics@1";
  static final String INSTRUCTION =
      "If measuring the task description's UTF-8 bytes, Unicode code points or lines is"
          + " necessary before completing the task, return only "
          + MARKER
          + ". This is a suggestion for human review. Do not add arguments to the marker."
          + " Otherwise follow the requested output format.";

  private TextToolProposal() {}

  static boolean matches(String content) {
    return content != null && MARKER.equals(content.strip());
  }
}
