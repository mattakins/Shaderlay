fn main() {
    // khronos-egl's static linking needs libEGL; GL functions resolve from libGLESv3.
    println!("cargo:rustc-link-lib=EGL");
    println!("cargo:rustc-link-lib=GLESv3");
}
