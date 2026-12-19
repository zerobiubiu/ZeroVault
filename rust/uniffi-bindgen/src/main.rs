//! 本地 UniFFI 绑定生成器入口；由 Cargo workspace 构建，不依赖全局安装。

fn main() {
    uniffi::uniffi_bindgen_main();
}
