use std::fs;
use std::path::{Path, PathBuf};

/// Minimal self-contained SHA-256 (FIPS 180-4) so build.rs has zero build-dependencies
/// and matches `java.security.MessageDigest.getInstance("SHA-256")` byte-for-byte.
struct Sha256 {
    h: [u32; 8],
    buf: [u8; 64],
    buf_len: usize,
    total_bits: u64,
}

impl Sha256 {
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    ];

    fn new() -> Self {
        Self {
            h: [
                0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
                0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
            ],
            buf: [0u8; 64],
            buf_len: 0,
            total_bits: 0,
        }
    }

    fn compress(&mut self, block: &[u8; 64]) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                block[i * 4],
                block[i * 4 + 1],
                block[i * 4 + 2],
                block[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16].wrapping_add(s0).wrapping_add(w[i - 7]).wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut h] = self.h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let t1 = h
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(Self::K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            h = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }
        let vals = [a, b, c, d, e, f, g, h];
        for i in 0..8 {
            self.h[i] = self.h[i].wrapping_add(vals[i]);
        }
    }

    fn update(&mut self, data: &[u8]) {
        self.total_bits = self.total_bits.wrapping_add((data.len() as u64) * 8);
        let mut idx = 0;
        if self.buf_len > 0 {
            let need = 64 - self.buf_len;
            let take = need.min(data.len());
            self.buf[self.buf_len..self.buf_len + take].copy_from_slice(&data[..take]);
            self.buf_len += take;
            idx += take;
            if self.buf_len == 64 {
                let blk = self.buf;
                self.compress(&blk);
                self.buf_len = 0;
            }
        }
        while idx + 64 <= data.len() {
            let mut blk = [0u8; 64];
            blk.copy_from_slice(&data[idx..idx + 64]);
            self.compress(&blk);
            idx += 64;
        }
        if idx < data.len() {
            let rem = data.len() - idx;
            self.buf[..rem].copy_from_slice(&data[idx..]);
            self.buf_len = rem;
        }
    }

    fn finalize_hex(mut self) -> String {
        let bits = self.total_bits;
        self.update(&[0x80]);
        let pad_len = if self.buf_len <= 56 {
            56 - self.buf_len
        } else {
            120 - self.buf_len
        };
        let zeros = [0u8; 64];
        let mut left = pad_len;
        while left > 0 {
            let take = left.min(64);
            self.update(&zeros[..take]);
            left -= take;
        }
        self.buf[56..64].copy_from_slice(&bits.to_be_bytes());
        let blk = self.buf;
        self.compress(&blk);
        let mut hex = String::with_capacity(64);
        for word in self.h {
            hex.push_str(&format!("{word:08x}"));
        }
        hex
    }
}

fn hash_file(hasher: &mut Sha256, label: &str, path: &Path) {
    println!("cargo:rerun-if-changed={}", path.display());
    let bytes = fs::read(path).unwrap_or_else(|e| panic!("failed to read {}: {e}", path.display()));
    hasher.update(label.as_bytes());
    hasher.update(b"\n");
    hasher.update(bytes.len().to_string().as_bytes());
    hasher.update(b"\n");
    hasher.update(&bytes);
    hasher.update(b"\n");
}

fn collect_rs_files(dir: &Path, label_prefix: &str, out: &mut Vec<(String, PathBuf)>) {
    println!("cargo:rerun-if-changed={}", dir.display());
    let mut dir_entries: Vec<PathBuf> = fs::read_dir(dir)
        .unwrap_or_else(|e| panic!("failed to list {}: {e}", dir.display()))
        .filter_map(|res| res.ok().map(|e| e.path()))
        .collect();
    dir_entries.sort();
    for path in dir_entries {
        let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
            continue;
        };
        if path.is_dir() {
            collect_rs_files(&path, &format!("{label_prefix}/{name}"), out);
        } else if name.ends_with(".rs") {
            out.push((format!("{label_prefix}/{name}"), path));
        }
    }
}

fn main() {
    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap());
    let mcphee_dir = manifest_dir.join("../../mcphee");
    let core_src_dir = mcphee_dir.join("core/src");
    let typing_src_dir = mcphee_dir.join("typing/src");
    let jni_src_dir = manifest_dir.join("src");

    let mut entries: Vec<(String, PathBuf)> = vec![
        ("mcphee-jni/Cargo.toml".into(), manifest_dir.join("Cargo.toml")),
        ("mcphee-jni/Cargo.lock".into(), manifest_dir.join("Cargo.lock")),
        ("mcphee-jni/build.rs".into(), manifest_dir.join("build.rs")),
        ("mcphee/core/Cargo.toml".into(), mcphee_dir.join("core/Cargo.toml")),
        ("mcphee/typing/Cargo.toml".into(), mcphee_dir.join("typing/Cargo.toml")),
        ("mcphee/spec/rules.json".into(), mcphee_dir.join("spec/rules.json")),
        ("mcphee/spec/vocabulary.json".into(), mcphee_dir.join("spec/vocabulary.json")),
    ];

    collect_rs_files(&jni_src_dir, "mcphee-jni/src", &mut entries);
    collect_rs_files(&core_src_dir, "mcphee/core/src", &mut entries);
    collect_rs_files(&typing_src_dir, "mcphee/typing/src", &mut entries);
    entries.sort_by(|a, b| a.0.cmp(&b.0));

    let mut hasher = Sha256::new();
    for (label, path) in &entries {
        hash_file(&mut hasher, label, path);
    }
    let digest = hasher.finalize_hex();
    println!("cargo:rustc-env=MCPHEE_JNI_SOURCE_SHA256={digest}");
}
