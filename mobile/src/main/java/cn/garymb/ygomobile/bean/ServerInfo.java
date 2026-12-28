package cn.garymb.ygomobile.bean;

import net.kk.xml.annotations.XmlElement;

@XmlElement("server")
public class ServerInfo {
    /** P2P 邀请码约战入口在服务器列表中的固定标记地址（仅用于识别入口，不用于真实连接） */
    public static final String P2P_SERVER_ADDR = "p2p://";

    @XmlElement("name")
    private String name;

    @XmlElement("desc")
    private String desc;
    @XmlElement("ip")
    private String serverAddr;
    @XmlElement("port")
    private int port;

    @XmlElement("player-name")
    private String playerName;
//    @XmlElement("password")
//    private String password;

    @XmlElement("keep")
    private boolean keep;

    public ServerInfo() {

    }

    public ServerInfo(String name, String desc,String serverAddr, int port) {
        this.name = name;
        this.desc = desc;
        this.serverAddr = serverAddr;
        this.port = port;
    }

    /** 创建列表中的 P2P 邀请码约战入口条目（仅作为列表占位项，实际展示文案取自资源） */
    public static ServerInfo createP2pEntry() {
        ServerInfo info = new ServerInfo();
        info.setName(P2P_SERVER_ADDR);
        info.setDesc("");
        info.setServerAddr(P2P_SERVER_ADDR);
        info.setPort(0);
        info.setPlayerName("");
        info.setKeep(true);
        return info;
    }

    public boolean isP2pEntry() {
        return P2P_SERVER_ADDR.equals(serverAddr);
    }

    public boolean isKeep() {
        return keep;
    }

    public void setKeep(boolean keep) {
        this.keep = keep;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDesc() {
        return desc;
    }

    public void setDesc(String desc) {
        this.desc = desc;
    }

    public String getServerAddr() {
        return serverAddr;
    }

    public void setServerAddr(String serverAddr) {
        this.serverAddr = serverAddr;
    }

    public int getPort() {
        return port;
    }

    public void setPort(int port) {
        this.port = port;
    }

    public String getPlayerName() {
        return playerName;
    }

    public void setPlayerName(String playerName) {
        this.playerName = playerName;
    }

//    public String getPassword() {
//        return password;
//    }
//
//    public void setPassword(String password) {
//        this.password = password;
//    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;

        ServerInfo that = (ServerInfo) o;

        if (port != that.port) return false;
        if (serverAddr != null ? !serverAddr.equals(that.serverAddr) : that.serverAddr != null)
            return false;
        return playerName != null ? playerName.equals(that.playerName) : that.playerName == null;

    }

    @Override
    public int hashCode() {
        int result = serverAddr != null ? serverAddr.hashCode() : 0;
        result = 31 * result + port;
        result = 31 * result + (playerName != null ? playerName.hashCode() : 0);
        return result;
    }

    @Override
    public String toString() {
        return "ServerInfo{" +
                "name='" + name + '\'' +
                "desc='" + desc + '\'' +
                ", serverAddr='" + serverAddr + '\'' +
                ", port=" + port +
                ", playerName='" + playerName + '\'' +
//                ", password='" + password + '\'' +
                '}';
    }
}
