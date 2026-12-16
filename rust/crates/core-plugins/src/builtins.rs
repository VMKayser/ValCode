//! Módulos WebAssembly integrados (compilados desde WAT por `wasmi`) para validar el sandbox de plugins W^X.

pub const TRIM_WHITESPACE_WAT: &str = r#"(module
  (memory (export "memory") 1 64)
  (global $heap (mut i32) (i32.const 1024))

  (func (export "alloc") (param $len i32) (result i32)
    (local $ptr i32)
    (local $need i32)
    (local $cur_bytes i32)
    (local $grow_pages i32)
    (local.set $ptr (global.get $heap))
    (local.set $need (i32.add (local.get $ptr) (local.get $len)))
    (local.set $cur_bytes (i32.mul (memory.size) (i32.const 65536)))
    (if (i32.gt_u (local.get $need) (local.get $cur_bytes))
      (then
        (local.set $grow_pages
          (i32.div_u
            (i32.add (i32.sub (local.get $need) (local.get $cur_bytes)) (i32.const 65535))
            (i32.const 65536)))
        (if (i32.eq (memory.grow (local.get $grow_pages)) (i32.const -1))
          (then (unreachable)))
      )
    )
    (global.set $heap (local.get $need))
    (local.get $ptr)
  )

  (func (export "run")
    (param $cmd_ptr i32) (param $cmd_len i32)
    (param $in_ptr i32) (param $in_len i32)
    (result i64)
    (local $out_ptr i32)
    (local $out_len i32)
    (local $line_start i32)
    (local $i i32)
    (local $b i32)
    (local $has_cr i32)
    (local $last i32)

    (local.set $out_ptr (call 0 (local.get $in_len)))
    (local.set $out_len (i32.const 0))
    (local.set $line_start (i32.const 0))
    (local.set $i (i32.const 0))

    (block $done
      (loop $scan
        (br_if $done (i32.ge_u (local.get $i) (local.get $in_len)))
        (local.set $b (i32.load8_u (i32.add (local.get $in_ptr) (local.get $i))))
        (if (i32.eq (local.get $b) (i32.const 10))
          (then
            (local.set $has_cr (i32.const 0))
            (if (i32.gt_u (local.get $out_len) (local.get $line_start))
              (then
                (if (i32.eq
                      (i32.load8_u (i32.add (local.get $out_ptr) (i32.sub (local.get $out_len) (i32.const 1))))
                      (i32.const 13))
                  (then
                    (local.set $has_cr (i32.const 1))
                    (local.set $out_len (i32.sub (local.get $out_len) (i32.const 1)))
                  )
                )
              )
            )
            (block $trim_done
              (loop $trim_loop
                (br_if $trim_done (i32.le_u (local.get $out_len) (local.get $line_start)))
                (local.set $last (i32.load8_u (i32.add (local.get $out_ptr) (i32.sub (local.get $out_len) (i32.const 1)))))
                (br_if $trim_done
                  (i32.eqz (i32.or (i32.eq (local.get $last) (i32.const 32)) (i32.eq (local.get $last) (i32.const 9)))))
                (local.set $out_len (i32.sub (local.get $out_len) (i32.const 1)))
                (br $trim_loop)
              )
            )
            (if (local.get $has_cr)
              (then
                (i32.store8 (i32.add (local.get $out_ptr) (local.get $out_len)) (i32.const 13))
                (local.set $out_len (i32.add (local.get $out_len) (i32.const 1)))
              )
            )
            (i32.store8 (i32.add (local.get $out_ptr) (local.get $out_len)) (i32.const 10))
            (local.set $out_len (i32.add (local.get $out_len) (i32.const 1)))
            (local.set $line_start (local.get $out_len))
          )
          (else
            (i32.store8 (i32.add (local.get $out_ptr) (local.get $out_len)) (local.get $b))
            (local.set $out_len (i32.add (local.get $out_len) (i32.const 1)))
          )
        )
        (local.set $i (i32.add (local.get $i) (i32.const 1)))
        (br $scan)
      )
    )

    ;; Última línea sin `\n` final
    (block $tail_done
      (loop $tail_loop
        (br_if $tail_done (i32.le_u (local.get $out_len) (local.get $line_start)))
        (local.set $last (i32.load8_u (i32.add (local.get $out_ptr) (i32.sub (local.get $out_len) (i32.const 1)))))
        (br_if $tail_done
          (i32.eqz (i32.or (i32.eq (local.get $last) (i32.const 32)) (i32.eq (local.get $last) (i32.const 9)))))
        (local.set $out_len (i32.sub (local.get $out_len) (i32.const 1)))
        (br $tail_loop)
      )
    )

    (i64.or
      (i64.shl (i64.extend_i32_u (local.get $out_ptr)) (i64.const 32))
      (i64.extend_i32_u (local.get $out_len))
    )
  )
)"#;

pub const CASE_TRANSFORM_WAT: &str = r#"(module
  (memory (export "memory") 1 64)
  (global $heap (mut i32) (i32.const 1024))

  (func (export "alloc") (param $len i32) (result i32)
    (local $ptr i32)
    (local $need i32)
    (local $cur_bytes i32)
    (local $grow_pages i32)
    (local.set $ptr (global.get $heap))
    (local.set $need (i32.add (local.get $ptr) (local.get $len)))
    (local.set $cur_bytes (i32.mul (memory.size) (i32.const 65536)))
    (if (i32.gt_u (local.get $need) (local.get $cur_bytes))
      (then
        (local.set $grow_pages
          (i32.div_u
            (i32.add (i32.sub (local.get $need) (local.get $cur_bytes)) (i32.const 65535))
            (i32.const 65536)))
        (if (i32.eq (memory.grow (local.get $grow_pages)) (i32.const -1))
          (then (unreachable)))
      )
    )
    (global.set $heap (local.get $need))
    (local.get $ptr)
  )

  (func (export "run")
    (param $cmd_ptr i32) (param $cmd_len i32)
    (param $in_ptr i32) (param $in_len i32)
    (result i64)
    (local $out_ptr i32)
    (local $i i32)
    (local $b i32)
    (local $to_upper i32)

    (local.set $out_ptr (call 0 (local.get $in_len)))
    (local.set $to_upper (i32.const 0))
    (if (i32.gt_u (local.get $cmd_len) (i32.const 0))
      (then
        (if (i32.eq (i32.load8_u (local.get $cmd_ptr)) (i32.const 117))
          (then (local.set $to_upper (i32.const 1)))
        )
      )
    )

    (local.set $i (i32.const 0))
    (block $done
      (loop $scan
        (br_if $done (i32.ge_u (local.get $i) (local.get $in_len)))
        (local.set $b (i32.load8_u (i32.add (local.get $in_ptr) (local.get $i))))
        (if (local.get $to_upper)
          (then
            (if (i32.and (i32.ge_u (local.get $b) (i32.const 97)) (i32.le_u (local.get $b) (i32.const 122)))
              (then (local.set $b (i32.sub (local.get $b) (i32.const 32))))
            )
          )
          (else
            (if (i32.and (i32.ge_u (local.get $b) (i32.const 65)) (i32.le_u (local.get $b) (i32.const 90)))
              (then (local.set $b (i32.add (local.get $b) (i32.const 32))))
            )
          )
        )
        (i32.store8 (i32.add (local.get $out_ptr) (local.get $i)) (local.get $b))
        (local.set $i (i32.add (local.get $i) (i32.const 1)))
        (br $scan)
      )
    )

    (i64.or
      (i64.shl (i64.extend_i32_u (local.get $out_ptr)) (i64.const 32))
      (i64.extend_i32_u (local.get $in_len))
    )
  )
)"#;
