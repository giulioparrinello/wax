//! The app shows the same page as the preview: web/ and shaders/ are copied next to each other before they go into the program.
use std::{fs, path::Path};

fn copy(from: &Path, to: &Path) {
    fs::create_dir_all(to).unwrap();
    for e in fs::read_dir(from).unwrap() {
        let e = e.unwrap();
        let (p, name) = (e.path(), e.file_name());
        if name == "phone.html" { continue; }               // only the television needs it
        if p.is_dir() { copy(&p, &to.join(name)) } else { fs::copy(&p, to.join(name)).unwrap(); }
    }
}

fn main() {
    let _ = fs::remove_dir_all("dist");
    for d in ["web", "shaders"] {
        copy(&Path::new("..").join(d), &Path::new("dist").join(d));
        println!("cargo:rerun-if-changed=../{d}");
    }
    tauri_build::build()
}
