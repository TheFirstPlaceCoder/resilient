# Performance measurements

The JMH runner compares a plain callable, accepted and rejected breaker calls, token acquisition, accepted and rejected bulkhead calls, retry without a failure and a four-policy chain. The operations use mutable per-thread inputs. The policy instances are shared across benchmark threads so the four-thread runs exercise contention.

The measured run used an AMD Ryzen 7 7735H with 8 cores and 16 logical processors, Windows 11 Home x64 build 26300, Oracle JDK 25.0.4.1 and JMH 1.37. It used two forks, two 500 ms warmup iterations and three 500 ms measurement iterations per fork, then repeated the trial with four threads. Each fork used a fixed 256 MiB heap and the GC profiler.

```powershell
.\scripts\benchmarks.ps1 -f 2 -wi 2 -i 3 -w 500ms -r 500ms -jvmArgs '-Xms256m -Xmx256m'
```

For POSIX, use `./scripts/benchmarks.sh` with the same options. The recorded command exited 0 in 112.7 seconds including packaging. Its JSON and console logs are in `test-reports/jmh-1.json`, `test-reports/jmh-4.json` and the matching log files.

| Workload | 1 thread, ns/op | 4 threads, ns/op | 1 thread, B/op | 4 threads, B/op |
| --- | ---: | ---: | ---: | ---: |
| Plain callable | 1.05 ± 0.26 | 1.10 ± 0.07 | 0.00 | 0.00 |
| Breaker accepted | 65.47 ± 6.16 | 855.62 ± 110.95 | 0.01 | 0.02 |
| Breaker rejected | 55.01 ± 12.77 | 263.87 ± 9.96 | 128.00 | 128.01 |
| Token acquisition | 29.55 ± 1.78 | 245.34 ± 32.46 | 0.00 | 0.01 |
| Bulkhead accepted | 86.75 ± 18.76 | 863.34 ± 44.81 | 104.01 | 104.02 |
| Bulkhead rejected | 9.44 ± 0.99 | 283.89 ± 45.10 | 40.00 | 40.01 |
| Retry without failure | 49.49 ± 1.50 | 48.82 ± 1.18 | 0.00 | 0.00 |
| Retry, breaker, rate limiter and bulkhead | 282.60 ± 51.28 | 778.12 ± 57.54 | 200.02 | 200.02 |

The timing columns report JMH means and 99.9% error estimates. Allocation columns report rounded normalized bytes per operation. These are short synthetic workloads from one workstation. End-to-end HTTP latency and tail latency require a separate workload. JMH 1.37 emitted JDK warnings about its use of deprecated Unsafe methods.
