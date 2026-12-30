#[no_mangle]
pub extern "C" fn lq_slow_ratio(fps: f64) -> f64 {
    if fps.is_finite() && fps >= 45. {
        fps / 30.
    } else {
        0.
    }
}

#[no_mangle]
pub extern "C" fn lq_pano_samples(seconds: f64, limit: i32) -> i32 {
    if !seconds.is_finite() || seconds <= 0. || limit < 2 {
        return 0;
    }
    ((seconds * 6.).ceil() as i32).clamp(2, limit)
}

#[no_mangle]
pub extern "C" fn lq_stack_count(count: i64) -> bool {
    (2..=16).contains(&count)
}

#[no_mangle]
pub extern "C" fn lq_pan_shift(dx: f64, dy: f64, w: i32, h: i32) -> bool {
    w > 0
        && h > 0
        && (w as f64 * 0.09..=w as f64 * 0.68).contains(&dx.abs())
        && dy.abs() <= h as f64 * 0.3
}

/// # Safety
/// Caller provides a writable array of len floats.
#[no_mangle]
pub unsafe extern "C" fn lq_feather(p: *mut f32, len: usize, w: usize, h: usize) -> bool {
    if p.is_null() || w == 0 || h == 0 || w.checked_mul(h) != Some(len) || len > 100_000_000 {
        return false;
    }
    let weights = std::slice::from_raw_parts_mut(p, len);
    for (y, row) in weights.chunks_exact_mut(w).enumerate() {
        let fy = ((y + 1).min(h - y) as f32 / (h / 8).max(1) as f32).min(1.);
        for (x, v) in row.iter_mut().enumerate() {
            let fx = ((x + 1).min(w - x) as f32 / (w / 5).max(1) as f32).min(1.);
            *v = (fx * fy).max(0.001);
        }
    }
    true
}

/// Correlation of two aligned grayscale projections. Reject too little overlap or a flat field.
/// # Safety
/// Both image buffers contain at least len contiguous bytes.
#[no_mangle]
pub unsafe extern "C" fn lq_correlation(
    a: *const u8,
    b: *const u8,
    len: usize,
    w: usize,
    h: usize,
    focal: f32,
    angle: f32,
    shift: f32,
    step: usize,
) -> f64 {
    if a.is_null()
        || b.is_null()
        || w < 7
        || h < 7
        || w.checked_mul(h) != Some(len)
        || len > 16_777_216
        || !(1..=64).contains(&step)
        || focal <= 0.
        || !focal.is_finite()
    {
        return -1.;
    }
    let (a, b) = (
        std::slice::from_raw_parts(a, len),
        std::slice::from_raw_parts(b, len),
    );
    let (cx, cy) = ((w - 1) as f32 / 2., (h - 1) as f32 / 2.);
    let (sin, cos) = angle.sin_cos();
    let (mut n, mut sa, mut sb, mut aa, mut bb, mut ab) = (0., 0., 0., 0., 0., 0.);
    for x in (3..w - 3).step_by(step) {
        let sx = x as f32 - cx;
        let d = cos - sin * sx / focal;
        if d <= 0. {
            continue;
        }
        let mx = cx + (cos * sx + sin * focal) / d;
        if !(2.0..(w - 2) as f32).contains(&mx) {
            continue;
        }
        let ix = mx.round() as usize;
        for y in (3..h - 3).step_by(step) {
            let my = cy + (y as f32 - cy - shift) / d;
            if !(2.0..(h - 2) as f32).contains(&my) {
                continue;
            }
            let (p, q) = (a[my.round() as usize * w + ix] as f64, b[y * w + x] as f64);
            n += 1.;
            sa += p;
            sb += q;
            aa += p * p;
            bb += q * q;
            ab += p * q;
        }
    }
    let variance: f64 = (n * aa - sa * sa) * (n * bb - sb * sb);
    if n < (len / (step * step * 4)) as f64 || variance <= 0. {
        -1.
    } else {
        (n * ab - sa * sb) / variance.sqrt()
    }
}

#[repr(C)]
pub struct Plane {
    pub data: *mut u8,
    pub capacity: usize,
    pub row: usize,
    pub pixel: usize,
}
impl Plane {
    fn fits(&self, w: usize, h: usize) -> bool {
        if self.data.is_null() || self.pixel == 0 || self.capacity > i32::MAX as usize {
            return false;
        }
        let Some(last) = (w - 1).checked_mul(self.pixel) else {
            return false;
        };
        last < self.row
            && (h - 1)
                .checked_mul(self.row)
                .and_then(|v| v.checked_add(last))
                .is_some_and(|v| v < self.capacity)
    }
    // Chroma planes may share backing memory (NV12/NV21). Do not create aliasing &mut slices.
    unsafe fn write(&self, x: usize, y: usize, value: i32) {
        self.data
            .add(y * self.row + x * self.pixel)
            .write(value.clamp(0, 255) as u8)
    }
}

/// # Safety
/// colors contains len ARGB words. planes points to three descriptors with writable
/// capacities valid for this call and disjoint from the descriptors and colors.
#[no_mangle]
pub unsafe extern "C" fn lq_yuv(
    colors: *const u32,
    len: usize,
    w: usize,
    h: usize,
    planes: *const Plane,
) -> bool {
    if colors.is_null()
        || planes.is_null()
        || w < 2
        || h < 2
        || w % 2 != 0
        || h % 2 != 0
        || len > 100_000_000
        || w.checked_mul(h) != Some(len)
    {
        return false;
    }
    let p = std::slice::from_raw_parts(planes, 3);
    if !p[0].fits(w, h) || !p[1].fits(w / 2, h / 2) || !p[2].fits(w / 2, h / 2) {
        return false;
    }
    for (y, row) in std::slice::from_raw_parts(colors, len)
        .chunks_exact(w)
        .enumerate()
    {
        for (x, &rgb) in row.iter().enumerate() {
            let (r, g, b) = (
                ((rgb >> 16) & 255) as i32,
                ((rgb >> 8) & 255) as i32,
                (rgb & 255) as i32,
            );
            p[0].write(x, y, ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
            if (x | y) & 1 == 0 {
                p[1].write(
                    x / 2,
                    y / 2,
                    ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128,
                );
                p[2].write(x / 2, y / 2, ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
            }
        }
    }
    true
}
