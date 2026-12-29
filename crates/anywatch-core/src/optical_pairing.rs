//! Clean-room Temporal Chrominance Optical Demodulator ("Particle Cloud" / Nebula).
//!
//! Zero Apple proprietary firmware assets. Pure signal processing in `#![forbid(unsafe_code)]` Rust:
//! 1. Accepts a sequence of $N \times N$ (`grid_size`, default 16) opponent chrominance frames
//!    ($C_b, C_r \in [-128, 127]$) captured with Camera2 `CONTROL_AE_LOCK=true`,
//!    `CONTROL_AWB_LOCK=true`, and fast shutter ($\le 1/240\text{s}$).
//! 2. Computes consecutive signed temporal chroma deltas:
//!    $\Delta C_{b,t}(x,y) = C_{b,t}(x,y) - C_{b,t-1}(x,y)$,
//!    $\Delta C_{r,t}(x,y) = C_{r,t}(x,y) - C_{r,t-1}(x,y)$.
//! 3. Phase-aligns each delta frame against the strongest initial pilot delta frame via
//!    inner-product sign correlation (handling arbitrary non-phase-locked camera vs 60/120Hz OLED beat).
//! 4. Accumulates rectified chrominance energy across 11–36 frames: moving white luminance
//!    particles cancel as zero-mean noise while the static hidden 2D chrominance matrix
//!    emerges with high SNR.
//! 5. Thresholds the accumulated 2D matrix into a binary bit-grid, normalized 0..255 heatmap,
//!    SNR confidence score, and deterministic hex payload candidate.

use crate::ProtocolError;

pub const DEFAULT_GRID_SIZE: usize = 16;
pub const MIN_ACCUM_FRAMES: usize = 11;
pub const MAX_ACCUM_FRAMES: usize = 36;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OpticalDemodResult {
    pub grid_size: usize,
    pub frame_count: usize,
    pub snr_score: u8, // 0..=100 confidence metric
    pub locked: bool,
    /// Normalized 0..=255 heatmap intensity per cell (`grid_size * grid_size` bytes)
    pub heatmap: Vec<u8>,
    /// Recovered binary matrix packed MSB-first (`(grid_size * grid_size + 7) / 8` bytes)
    pub bit_payload: Vec<u8>,
}

/// Analyze a contiguous batch of `frame_count` opponent chrominance frames.
///
/// Layout of `cb_frames` and `cr_frames`: each has length `frame_count * grid_size * grid_size`,
/// containing signed `i8` chroma samples (`sample - 128` from Android YUV_420_888 U/V planes).
pub fn demodulate_temporal_chroma(
    grid_size: usize,
    cb_frames: &[i8],
    cr_frames: &[i8],
) -> Result<OpticalDemodResult, ProtocolError> {
    if !(4..=64).contains(&grid_size) {
        return Err(ProtocolError::InvalidFieldValue {
            field: "grid_size",
            value: grid_size.min(255) as u8,
        });
    }
    let cells = grid_size * grid_size;
    if cb_frames.len() != cr_frames.len() || cb_frames.len() < cells * 2 {
        return Err(ProtocolError::FrameTooShort {
            expected_min: cells * 2,
            actual: cb_frames.len().min(cr_frames.len()),
        });
    }

    let frame_count = (cb_frames.len() / cells).min(MAX_ACCUM_FRAMES);
    let mut accum = vec![0i64; cells];
    let mut pilot_cb: Option<Vec<i32>> = None;
    let mut pilot_cr: Option<Vec<i32>> = None;
    let mut delta_energy_sum: f64 = 0.0;
    let mut used_deltas: usize = 0;

    for t in 1..frame_count {
        let prev_off = (t - 1) * cells;
        let curr_off = t * cells;
        let mut d_cb = vec![0i32; cells];
        let mut d_cr = vec![0i32; cells];
        let mut energy: i64 = 0;

        for i in 0..cells {
            let db = (cb_frames[curr_off + i] as i32) - (cb_frames[prev_off + i] as i32);
            let dr = (cr_frames[curr_off + i] as i32) - (cr_frames[prev_off + i] as i32);
            d_cb[i] = db;
            d_cr[i] = dr;
            energy += (db as i64) * (db as i64) + (dr as i64) * (dr as i64);
        }

        // Skip near-zero beat frames where camera sampled the same display phase twice
        if energy < (cells as i64) * 4 {
            continue;
        }

        // Lock pilot reference from the first strong chrominance transition frame
        let sign: i64 = match (&pilot_cb, &pilot_cr) {
            (None, None) => {
                pilot_cb = Some(d_cb.clone());
                pilot_cr = Some(d_cr.clone());
                1
            }
            (Some(p_cb), Some(p_cr)) => {
                let mut dot: i64 = 0;
                for i in 0..cells {
                    dot += (d_cb[i] as i64) * (p_cb[i] as i64) + (d_cr[i] as i64) * (p_cr[i] as i64);
                }
                if dot >= 0 { 1 } else { -1 }
            }
            _ => 1,
        };

        for i in 0..cells {
            // Project opponent chroma onto primary modulation axis (Cb - Cr opponent contrast)
            let combined = (d_cb[i] as i64) - (d_cr[i] as i64);
            accum[i] += sign * combined;
        }
        delta_energy_sum += (energy as f64 / cells as f64).sqrt();
        used_deltas += 1;
    }

    // Normalize accumulated response to 0..255 heatmap & compute SNR separation
    let mut min_v = i64::MAX;
    let mut max_v = i64::MIN;
    let mut mean: f64 = 0.0;
    for &v in &accum {
        if v < min_v {
            min_v = v;
        }
        if v > max_v {
            max_v = v;
        }
        mean += v as f64;
    }
    mean /= cells as f64;

    let mut pos_sum = 0.0f64;
    let mut pos_cnt = 0usize;
    let mut neg_sum = 0.0f64;
    let mut neg_cnt = 0usize;
    for &v in &accum {
        let centered = (v as f64) - mean;
        if centered >= 0.0 {
            pos_sum += centered;
            pos_cnt += 1;
        } else {
            neg_sum += -centered;
            neg_cnt += 1;
        }
    }

    let separation = if pos_cnt > 0 && neg_cnt > 0 {
        (pos_sum / pos_cnt as f64) + (neg_sum / neg_cnt as f64)
    } else {
        0.0
    };
    let span = (max_v - min_v).max(1) as f64;
    let avg_delta_amp = if used_deltas > 0 {
        delta_energy_sum / used_deltas as f64
    } else {
        0.0
    };

    // Confidence scales with number of coherent deltas, bimodal separation, and amplitude
    let snr_raw = if used_deltas == 0 || avg_delta_amp < 2.0 {
        0.0
    } else {
        let coherence = (separation / (span * 0.5)).clamp(0.0, 1.0);
        let frame_factor = (used_deltas as f64 / MIN_ACCUM_FRAMES as f64).clamp(0.0, 1.0);
        let amp_factor = (avg_delta_amp / 16.0).clamp(0.0, 1.0);
        coherence * frame_factor * amp_factor * 100.0
    };
    let snr_score = snr_raw.round().clamp(0.0, 100.0) as u8;
    let locked = frame_count >= MIN_ACCUM_FRAMES && snr_score >= 55;

    let mut heatmap = Vec::with_capacity(cells);
    let mut bit_payload = vec![0u8; cells.div_ceil(8)];
    for (idx, &v) in accum.iter().enumerate() {
        let norm = (((v - min_v) as f64 / span) * 255.0).round().clamp(0.0, 255.0) as u8;
        heatmap.push(norm);
        if (v as f64) >= mean {
            bit_payload[idx / 8] |= 1u8 << (7 - (idx % 8));
        }
    }

    Ok(OpticalDemodResult {
        grid_size,
        frame_count,
        snr_score,
        locked,
        heatmap,
        bit_payload,
    })
}

/// Generate a realistic synthetic 24-frame temporal-chrominance test capture with
/// phase drift and white-particle noise to verify the demodulator end-to-end.
pub fn generate_synthetic_chroma_sequence(
    grid_size: usize,
    frame_count: usize,
    pattern_seed: u64,
) -> (Vec<u8>, Vec<i8>, Vec<i8>) {
    let cells = grid_size * grid_size;
    let mut expected_bits = vec![0u8; cells.div_ceil(8)];
    let mut x = pattern_seed | 1;
    let mut next_u64 = || {
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        x
    };

    let mut grid_sign = vec![1i32; cells];
    for i in 0..cells {
        let bit = (next_u64() & 1) as u8;
        if bit == 1 {
            expected_bits[i / 8] |= 1u8 << (7 - (i % 8));
            grid_sign[i] = 1;
        } else {
            grid_sign[i] = -1;
        }
    }

    let mut cb = Vec::with_capacity(frame_count * cells);
    let mut cr = Vec::with_capacity(frame_count * cells);

    // Simulate non-phase-locked camera beat (some frames repeat phase, most alternate)
    let mut phase: i32 = 1;
    for t in 0..frame_count {
        if t % 5 != 0 {
            phase = -phase;
        }
        for &g in &grid_sign {
            let noise_b = ((next_u64() % 11) as i32) - 5;
            let noise_r = ((next_u64() % 11) as i32) - 5;
            // Complementary chrominance modulation (+Cb / -Cr on frame A, -Cb / +Cr on frame B)
            let val_b = (phase * g * 24 + noise_b).clamp(-127, 127) as i8;
            let val_r = (-phase * g * 24 + noise_r).clamp(-127, 127) as i8;
            cb.push(val_b);
            cr.push(val_r);
        }
    }

    (expected_bits, cb, cr)
}
