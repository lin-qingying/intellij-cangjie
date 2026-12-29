# Platform

This directory is reserved for IntelliJ Platform compatibility layers.

Supported build profiles are `261`, `262`, and `263`. Each profile consumes a complete matching Maven frontend release set from the main repository and produces a separate plugin archive. Keep version-specific adapters here instead of spreading them across business modules. See [the frontend release contract](FRONTEND_RELEASES.md).
