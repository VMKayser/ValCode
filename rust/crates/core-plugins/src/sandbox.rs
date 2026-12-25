//! Sandbox WebAssembly puro en Rust con `wasmi` (sin JIT, 100% compatible con W^X).
//! Limita estrictamente memoria lineal (<= 4 MiB) y CPU por ejecución (`fuel`), sin acceso a WASI/red/FS.

use core_l10n::t;
use wasmi::{Config, Engine, Linker, Module, Store, StoreLimits, StoreLimitsBuilder, TrapCode};

use crate::PluginError;

pub const MAX_PLUGIN_WASM_BYTES: usize = 4 * 1024 * 1024;
pub const MAX_PLUGIN_MEMORY_BYTES: usize = 4 * 1024 * 1024;
pub const DEFAULT_PLUGIN_FUEL: u64 = 5_000_000;

struct SandboxState {
    limits: StoreLimits,
}

pub struct SandboxOutput {
    pub output_text: String,
    pub fuel_consumed: u64,
}

pub fn validate_wasm_module(bytes: &[u8]) -> Result<(), PluginError> {
    if bytes.len() > MAX_PLUGIN_WASM_BYTES {
        return Err(PluginError::InvalidManifest(
            t!("El módulo WASM excede el límite de 4 MiB").into(),
        ));
    }
    let engine = build_sandbox_engine();
    Module::new(&engine, bytes).map_err(|e| PluginError::Compile(e.to_string()))?;
    Ok(())
}

pub fn execute_wasm_bytes(
    module_bytes: &[u8],
    command_id: &str,
    input_text: &str,
    fuel_budget: u64,
) -> Result<SandboxOutput, PluginError> {
    if module_bytes.len() > MAX_PLUGIN_WASM_BYTES {
        return Err(PluginError::InvalidManifest(
            t!("El módulo WASM excede el límite de 4 MiB").into(),
        ));
    }

    let engine = build_sandbox_engine();
    let module = Module::new(&engine, module_bytes).map_err(|e| PluginError::Compile(e.to_string()))?;

    let limits = StoreLimitsBuilder::new()
        .memory_size(MAX_PLUGIN_MEMORY_BYTES)
        .instances(4)
        .tables(4)
        .build();
    let mut store = Store::new(&engine, SandboxState { limits });
    store.limiter(|s| &mut s.limits);
    store
        .set_fuel(fuel_budget)
        .map_err(|e| PluginError::Runtime(e.to_string()))?;

    // Linker vacío: cero imports WASI / filesystem / sockets / JNI.
    let linker = Linker::<SandboxState>::new(&engine);
    let instance = linker
        .instantiate_and_start(&mut store, &module)
        .map_err(classify_wasmi_error)?;

    let memory = instance
        .get_memory(&store, "memory")
        .ok_or_else(|| PluginError::Runtime(t!("El plugin WASM no exporta `memory`").into()))?;
    let alloc_fn = instance
        .get_typed_func::<i32, i32>(&store, "alloc")
        .map_err(|e| PluginError::Runtime(t!("Falta función `alloc(i32)->i32`: {0}", e)))?;
    let run_fn = instance
        .get_typed_func::<(i32, i32, i32, i32), i64>(&store, "run")
        .map_err(|e| PluginError::Runtime(t!("Falta función `run(i32,i32,i32,i32)->i64`: {0}", e)))?;

    let cmd_bytes = command_id.as_bytes();
    let in_bytes = input_text.as_bytes();
    let cmd_len = i32::try_from(cmd_bytes.len())
        .map_err(|_| PluginError::MemoryLimitExceeded)?;
    let in_len = i32::try_from(in_bytes.len())
        .map_err(|_| PluginError::MemoryLimitExceeded)?;

    let cmd_ptr = alloc_fn
        .call(&mut store, cmd_len)
        .map_err(classify_wasmi_error)?;
    let in_ptr = alloc_fn
        .call(&mut store, in_len)
        .map_err(classify_wasmi_error)?;

    write_guest_slice(&memory, &mut store, cmd_ptr, cmd_bytes)?;
    write_guest_slice(&memory, &mut store, in_ptr, in_bytes)?;

    let packed = run_fn
        .call(&mut store, (cmd_ptr, cmd_len, in_ptr, in_len))
        .map_err(classify_wasmi_error)?;

    let out_ptr = ((packed as u64) >> 32) as usize;
    let out_len = ((packed as u64) & 0xFFFF_FFFF) as usize;

    let mem_data = memory.data(&store);
    let end = out_ptr
        .checked_add(out_len)
        .filter(|&e| e <= mem_data.len() && out_len <= MAX_PLUGIN_MEMORY_BYTES)
        .ok_or_else(|| {
            PluginError::Runtime(t!("Puntero/longitud de salida WASM fuera de memoria lineal").into())
        })?;

    let output_text = std::str::from_utf8(&mem_data[out_ptr..end])
        .map_err(|_| PluginError::Runtime(t!("La salida del plugin WASM no es UTF-8 válido").into()))?
        .to_owned();

    let remaining_fuel = store.get_fuel().unwrap_or(0);
    let fuel_consumed = fuel_budget.saturating_sub(remaining_fuel);

    Ok(SandboxOutput {
        output_text,
        fuel_consumed,
    })
}

fn build_sandbox_engine() -> Engine {
    let mut cfg = Config::default();
    cfg.consume_fuel(true);
    Engine::new(&cfg)
}

fn write_guest_slice(
    memory: &wasmi::Memory,
    store: &mut Store<SandboxState>,
    ptr: i32,
    bytes: &[u8],
) -> Result<(), PluginError> {
    if bytes.is_empty() {
        return Ok(());
    }
    let start = usize::try_from(ptr).map_err(|_| PluginError::Runtime(t!("Puntero WASM negativo").into()))?;
    let mem = memory.data_mut(store);
    let end = start
        .checked_add(bytes.len())
        .filter(|&e| e <= mem.len())
        .ok_or_else(|| PluginError::Runtime(t!("Escritura fuera de memoria lineal WASM").into()))?;
    mem[start..end].copy_from_slice(bytes);
    Ok(())
}

fn classify_wasmi_error(err: wasmi::Error) -> PluginError {
    if matches!(err.as_trap_code(), Some(TrapCode::OutOfFuel)) {
        return PluginError::FuelExhausted;
    }
    let msg = err.to_string();
    if msg.contains("OutOfFuel") || msg.contains("out of fuel") {
        return PluginError::FuelExhausted;
    }
    if msg.contains("Memory") && (msg.contains("limit") || msg.contains("OutOfBounds")) {
        return PluginError::MemoryLimitExceeded;
    }
    PluginError::Runtime(msg)
}
