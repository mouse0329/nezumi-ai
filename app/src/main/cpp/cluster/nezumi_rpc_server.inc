#include "nezumi_rpc_fd.h"
#include <fcntl.h>
#include <unistd.h>

static bool nezumi_rpc_serve_fd(int fd, ggml_backend_dev_t device, size_t threads) {
    if (!nezumi_rpc_is_local_stream(fd) || device == nullptr || threads == 0) return false;
    int copy = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (copy < 0) return false;
    auto socket = socket_t::from_fd(copy);
    if (!socket) {
        close(copy);
        return false;
    }
    ggml_backend_t backend = ggml_backend_dev_init(device, nullptr);
    if (!backend) return false;
    ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(device);
    auto set_threads = reg ? (ggml_backend_set_n_threads_t)ggml_backend_reg_get_proc_address(
        reg, "ggml_backend_set_n_threads") : nullptr;
    if (set_threads) set_threads(backend, threads);
    rpc_serve_client({backend}, nullptr, socket);
    ggml_backend_free(backend);
    return true;
}
