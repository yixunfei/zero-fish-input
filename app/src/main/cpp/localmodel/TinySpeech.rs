// A single synchronous call owns the transcription and its borrow of the model.
use std::{panic, ptr, slice, sync::Once};
use tinyasr::{Files, Models, Transcription};

static QUIET: Once = Once::new();

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zi_tiny_load(
    asr: *const u8, asr_len: usize, vad: *const u8, vad_len: usize,
) -> *mut Models {
    // This static library has a private Rust runtime. Never print panic details.
    QUIET.call_once(|| panic::set_hook(Box::new(|_| {})));
    if asr.is_null() || vad.is_null() || asr_len != 49_852_403 || vad_len != 2_204_103 {
        return ptr::null_mut();
    }
    panic::catch_unwind(panic::AssertUnwindSafe(|| {
        // The bounded gzip reader checks both exact expanded lengths before this call.
        let models = Models::load(unsafe { Files {
            asr: slice::from_raw_parts(asr, asr_len),
            vad: slice::from_raw_parts(vad, vad_len),
        }}).ok()?;
        Some(Box::into_raw(Box::new(models)))
    })).ok().flatten().unwrap_or(ptr::null_mut())
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zi_tiny_free(models: *mut Models) {
    if !models.is_null() {
        drop(unsafe { Box::from_raw(models) });
    }
}

#[unsafe(no_mangle)]
pub unsafe extern "C" fn zi_tiny_decode(
    models: *const Models, samples: *const f32, count: usize, output: *mut u8, capacity: usize,
    stopped: extern "C" fn(*mut std::ffi::c_void) -> bool, context: *mut std::ffi::c_void,
) -> usize {
    if models.is_null() || samples.is_null() || output.is_null() || !(1..=480_000).contains(&count) {
        return 0;
    }
    panic::catch_unwind(panic::AssertUnwindSafe(|| {
        // JNI keeps the model, PCM, result buffer and cancellation context alive until return.
        let mut file = Transcription::new(unsafe { &*models }, "zh", 4).ok()?;
        file.push(unsafe { slice::from_raw_parts(samples, count) });
        file.finish();
        let mut offset = 0usize;
        for _ in 0..128 {
            if stopped(context) { return None; }
            let Some(words) = file.next() else { return Some(offset); };
            for mut word in words {
                let len = word.text.len();
                if len > capacity - offset { return None; }
                unsafe {
                    ptr::copy_nonoverlapping(word.text.as_ptr(), output.add(offset), len);
                    for byte in word.text.as_bytes_mut() { ptr::write_volatile(byte, 0); }
                }
                offset += len;
            }
        }
        None
    })).ok().flatten().unwrap_or(0)
}
