macro package patternmacros

import std.ast.*

public macro EmitReferenceUses(input: Tokens): Tokens {
    return quote(
        public func referenceSurfaceUse(): Int64 {
            generatedCount += 1
            println(generatedLabel)
            if (generatedFlag) {
                println(generatedCount)
            }
            return generatedCount
        }
    )
}
