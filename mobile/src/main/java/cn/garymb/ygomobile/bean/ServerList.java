package cn.garymb.ygomobile.bean;

import net.kk.xml.annotations.XmlElement;

import java.util.ArrayList;
import java.util.List;

/**
 * 将服务器列表写入xml文件时利用的PO类
 */
@XmlElement("servers")
public class ServerList {
    @XmlElement("version")
    private int vercode = 0;
    /* xml中没有任何<server>节点时解析器不会给该字段赋值，因此必须给出空列表初值，避免调用方拿到null */
    @XmlElement("server")
    private List<ServerInfo> mServerInfoList = new ArrayList<>();

    public ServerList() {

    }

    public int getVercode() {
        return vercode;
    }

    public ServerList(int version, List<ServerInfo> serverInfoList) {
        this.mServerInfoList = serverInfoList == null ? new ArrayList<>() : serverInfoList;
        this.vercode = version;
    }

    public List<ServerInfo> getServerInfoList() {
        if (mServerInfoList == null) {
            mServerInfoList = new ArrayList<>();
        }
        return mServerInfoList;
    }

    public void setServerInfoList(List<ServerInfo> serverInfoList) {
        mServerInfoList = serverInfoList == null ? new ArrayList<>() : serverInfoList;
    }

    @Override
    public String toString() {
        return "ServerList{" +
                "mServerInfoList=" + mServerInfoList +
                '}';
    }
}
