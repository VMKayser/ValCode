//! Host-only CLI helper used by Gradle to generate Kotlin UniFFI bindings.

fn main() {
    uniffi::uniffi_bindgen_main();
}
