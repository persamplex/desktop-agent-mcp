FROM python:3.12-slim
WORKDIR /app
RUN pip install --no-cache-dir 'fastapi>=0.115,<1' 'uvicorn[standard]>=0.34,<1' 'cryptography>=44,<50' 'rich>=13,<16' 'mcp>=1.12,<2'
COPY protocol.py server.py supervisor.py remote_actions.py ui_atlas.py ui_skills.py mental_simulation.py app_map_planner.py task_preflight.py adaptive_goal.py adaptive_feedback.py adaptive_planner.py start.sh ./
RUN groupadd -g 10001 hub && useradd -u 10001 -g hub -M -s /bin/bash hub && mkdir -p /data && chown -R 10001:10001 /data /app
USER 10001:10001
ENV HUB_DB=/data/hub.sqlite3
EXPOSE 8765 8766
CMD ["/bin/bash","/app/start.sh"]
