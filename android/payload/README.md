Put the two payload files here before building (CI does this for you):

- `metroid-airdrop.ko`  - patched qca_cld3_wcn7750 module (AWDL), built for your exact kernel
- `owly`                - owly-aarch64-musl userspace binary

Optional: `-Ppayload.dir=/other/dir` on the gradle command line.
