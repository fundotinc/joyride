package inc.fun.joyride;

interface IShizukuAdbService {
    String execInput(in String[] args) = 1;
    String execShell(String command) = 2;
    void destroy() = 16777114;
}
