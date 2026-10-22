class FrameworkDocumentationSmoke {
    /** generatedApiValue documentation marker. */
    int generatedApiValue() { return 42; }

    /** generatedCount documentation marker. */
    int generatedCount() { return 1; }

    void useGeneratedValues() {
        generatedApiValue();
        generatedCount();
    }
}
