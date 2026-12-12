#include "nezumi_rpc_fd.h"
#include <fcntl.h>
#include <unordered_map>

static std::mutex nezumi_rpc_fd_mutex;
static std::unordered_map<int, int> nezumi_rpc_fds;

bool nezumi_rpc_is_local_stream(int fd) {
    sockaddr_storage peer = {};
    socklen_t peer_size = sizeof(peer);
    int type = 0;
    socklen_t type_size = sizeof(type);
    return fd >= 0 && getpeername(fd, reinterpret_cast<sockaddr *>(&peer), &peer_size) == 0 &&
        peer.ss_family == AF_UNIX &&
        getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &type_size) == 0 && type == SOCK_STREAM;
}

bool nezumi_rpc_register_fd(int endpoint, int fd) {
    if (endpoint < 1 || endpoint > 65535 || !nezumi_rpc_is_local_stream(fd)) return false;
    std::lock_guard<std::mutex> lock(nezumi_rpc_fd_mutex);
    if (nezumi_rpc_fds.count(endpoint) != 0) return false;
    int copy = fcntl(fd, F_DUPFD_CLOEXEC, 0);
    if (copy < 0) return false;
    nezumi_rpc_fds.emplace(endpoint, copy);
    return true;
}

void nezumi_rpc_cancel_fd(int endpoint) {
    std::lock_guard<std::mutex> lock(nezumi_rpc_fd_mutex);
    auto it = nezumi_rpc_fds.find(endpoint);
    if (it == nezumi_rpc_fds.end()) return;
    close(it->second);
    nezumi_rpc_fds.erase(it);
}

static int nezumi_rpc_take_fd(int endpoint) {
    std::lock_guard<std::mutex> lock(nezumi_rpc_fd_mutex);
    auto it = nezumi_rpc_fds.find(endpoint);
    if (it == nezumi_rpc_fds.end()) return -1;
    int fd = it->second;
    nezumi_rpc_fds.erase(it);
    return fd;
}

socket_ptr socket_t::from_fd(int fd) {
    if (fd < 0) return nullptr;
    return socket_ptr(new socket_t(std::make_unique<impl>(fd)));
}
