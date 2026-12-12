"""Build an Android RPC backend which only accepts app-owned socket pairs."""

import pathlib
import sys


def replace_once(text, old, new):
    if text.count(old) != 1:
        raise RuntimeError(f"Unexpected llama.cpp RPC source: {old!r}")
    return text.replace(old, new, 1)


def write_if_changed(path, content):
    if not path.exists() or path.read_text(encoding="utf-8") != content:
        with path.open("w", encoding="utf-8", newline="\n") as output:
            output.write(content)


def main():
    source = pathlib.Path(sys.argv[1])
    output = pathlib.Path(sys.argv[2])
    output.mkdir(parents=True, exist_ok=True)

    header = (source / "transport.h").read_text(encoding="utf-8")
    header = replace_once(
        header,
        "    static socket_ptr connect(const char * host, int port);",
        "    static socket_ptr connect(const char * host, int port);\n"
        "    static socket_ptr from_fd(int fd);",
    )
    write_if_changed(output / "transport.h", header)

    transport = (source / "transport.cpp").read_text(encoding="utf-8")
    transport = replace_once(
        transport,
        "socket_ptr socket_t::create_server(const char * host, int port) {",
        "socket_ptr socket_t::create_server(const char * host, int port) {\n"
        "    return nullptr;",
    )
    transport = replace_once(
        transport,
        "socket_ptr socket_t::connect(const char * host, int port) {",
        '#include "nezumi_rpc_transport.inc"\n\n'
        "socket_ptr socket_t::connect(const char * host, int port) {\n"
        '    if (std::strcmp(host, "nezumi-fd") != 0) return nullptr;\n'
        "    return socket_t::from_fd(nezumi_rpc_take_fd(port));",
    )
    write_if_changed(output / "transport.cpp", transport)

    rpc = (source / "ggml-rpc.cpp").read_text(encoding="utf-8")
    rpc = replace_once(
        rpc,
        "static std::unordered_map<std::string, std::weak_ptr<rpc_dispatcher>> dispatchers;",
        "static std::unordered_map<std::string, std::shared_ptr<rpc_dispatcher>> dispatchers;",
    )
    rpc = replace_once(
        rpc,
        "        if (auto dispatcher = it->second.lock()) {\n"
        "            return dispatcher;\n"
        "        }",
        "        return it->second;",
    )
    rpc = replace_once(
        rpc,
        "            case RPC_CMD_COMM_INIT: {",
        "            case RPC_CMD_COMM_INIT: {\n"
        '                LOG_ERROR("Peer communication is disabled in Nezumi RPC\\n");\n'
        "                return;",
    )
    rpc = replace_once(
        rpc,
        "static void * ggml_backend_rpc_get_proc_address(ggml_backend_reg_t reg, const char * name) {",
        '#include "nezumi_rpc_server.inc"\n\n'
        "static void * ggml_backend_rpc_get_proc_address(ggml_backend_reg_t reg, const char * name) {\n"
        '    if (std::strcmp(name, "nezumi_rpc_register_fd") == 0) return (void *)nezumi_rpc_register_fd;\n'
        '    if (std::strcmp(name, "nezumi_rpc_cancel_fd") == 0) return (void *)nezumi_rpc_cancel_fd;\n'
        '    if (std::strcmp(name, "nezumi_rpc_serve_fd") == 0) return (void *)nezumi_rpc_serve_fd;',
    )
    write_if_changed(output / "ggml-rpc.cpp", rpc)


if __name__ == "__main__":
    main()
